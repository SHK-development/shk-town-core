package kr.shkworld.shktown.service.phone;

import io.papermc.paper.event.player.AsyncChatEvent;
import kr.shkworld.shktown.config.reload.LiveConfigs;
import kr.shkworld.shktown.core.phone.SmsRules;
import kr.shkworld.shktown.integration.glyphwork.OpenScreen;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.phone.PhoneStorage;
import kr.shkworld.shktown.task.PlayerTasks;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * 폰 연락처·문자 앱 (contacts.md, 시험적 임시안). 명령 {@code /연락처 [추가|삭제|차단|차단해제 <플레이어>]},
 * {@code /문자 <플레이어> <내용>}, {@code /문자 쓰기 <플레이어>}(다음 채팅 한 줄을 문자로 보낸다, 폰 화면용),
 * {@code /문자 읽음 <번호>}(폰 화면에서 연 문자를 안내 없이 읽음 처리), {@code /문자함},
 * 상태 값 {@code %shktown_phone_*%}, {@code %shktown_sms_*%}. 접속할 때 미리 읽고, 새로 읽은 값이 달라졌으면 열린 화면을 다시 그린다.
 *
 * <p>운영진 열람·신고 기능은 두지 않는다 (CONTACTS-REQ-008). 문자는 보관 기간이 지나면 지운다.
 */
public final class PhoneContacts implements Listener {
    /** 운영 임시값 (contacts.md CONTACTS-REQ-001·004·005). */
    public record Settings(int maxContacts, int maxStored, Duration keep, int maxLength, int perMinute) {
        /** 내용 칸이 VARCHAR(200)이라 길이는 200을 넘을 수 없다. */
        private static final int COLUMN_LENGTH = 200;

        /** config.yml의 {@code phone.contacts}·{@code phone.sms}. 범위를 벗어난 값은 가까운 허용값으로 맞춘다. */
        public static Settings load(ConfigurationSection config) {
            return new Settings(Math.max(1, config.getInt("phone.contacts.max", 50)),
                    Math.max(1, config.getInt("phone.sms.max-stored", 100)),
                    Duration.ofDays(Math.max(1, config.getInt("phone.sms.keep-days", 14))),
                    Math.min(COLUMN_LENGTH, Math.max(1, config.getInt("phone.sms.max-length", COLUMN_LENGTH))),
                    Math.max(1, config.getInt("phone.sms.per-minute", 10)));
        }
    }

    /** @param recent 최근 문자, 새것부터 {@value #SCREEN_MESSAGES}개까지 */
    private record View(List<UUID> contacts, List<UUID> blocked, int unread, int stored, List<PhoneStorage.Message> recent, long readAt) {
        private boolean sameAs(View other) {
            return other != null && contacts.equals(other.contacts) && blocked.equals(other.blocked) && unread == other.unread
                    && stored == other.stored && recent.equals(other.recent);
        }
    }

    /** {@code /문자 쓰기} 뒤 다음 채팅을 기다리는 상대. {@code startedAt}은 다시 시작한 것과 구분한다. */
    private record Draft(UUID to, long startedAt) {}

    private static final String WRITE = "쓰기";
    private static final String MARK_READ = "읽음";
    private static final String CANCEL = "취소";
    private static final long DRAFT_SECONDS = 60;
    /** 폰 문자 화면이 한 번에 보여 주는 문자 수와 본문 줄 수. */
    private static final int SCREEN_MESSAGES = 4;
    private static final int SCREEN_LINES = 3;

    private static final int INBOX_PAGE = 10;
    private static final long FRESH_MILLIS = 3_000;
    private static final long PURGE_PERIOD_TICKS = 20L * 60 * 60;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm");
    private static final DateTimeFormatter TODAY = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter EARLIER = DateTimeFormatter.ofPattern("MM-dd");

    private final JavaPlugin plugin;
    private final DataSource database;
    private final PlayerTasks tasks;
    private final PhoneStorage storage;
    private final Messages messages;
    /** 문자 정리(비동기)도 읽는다. */
    private volatile Settings settings;
    private final SmsRules rules;
    private final ZoneId zone;
    /** 채팅을 할 수 없는 상태(기절)인가. 비동기 채팅 이벤트에서 부른다. */
    private final Predicate<UUID> silenced;
    private final Map<UUID, Draft> drafts = new ConcurrentHashMap<>();
    private final Map<UUID, View> views = new ConcurrentHashMap<>();
    private final Set<UUID> reading = ConcurrentHashMap.newKeySet();
    /** 읽는 동안 값이 바뀌어 한 번 더 읽을 플레이어. 메인 스레드에서만 쓴다. */
    private final Set<UUID> changed = new HashSet<>();
    private final OpenScreen screen;

    public PhoneContacts(JavaPlugin plugin, DataSource database, PlayerTasks tasks, PhoneStorage storage,
                         Messages messages, Settings settings, ZoneId zone, Predicate<UUID> silenced, OpenScreen screen) {
        this.plugin = plugin;
        this.database = database;
        this.tasks = tasks;
        this.storage = storage;
        this.messages = messages;
        this.settings = settings;
        this.rules = new SmsRules(settings.maxLength(), settings.perMinute());
        this.zone = zone;
        this.silenced = silenced;
        this.screen = screen;
    }

    /** config.yml 다시 읽기. 저장된 연락처·문자와 최근 보낸 기록은 그대로다. */
    public LiveConfigs.Change prepareReload(ConfigurationSection config) {
        var loaded = Settings.load(config);
        return LiveConfigs.Change.of(() -> {
            settings = loaded;
            rules.limits(loaded.maxLength(), loaded.perMinute());
        });
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        Objects.requireNonNull(plugin.getCommand("연락처"), "plugin.yml에 없는 명령: 연락처")
                .setExecutor((sender, command, label, args) -> {
                    contacts(sender, args);
                    return true;
                });
        Objects.requireNonNull(plugin.getCommand("문자"), "plugin.yml에 없는 명령: 문자")
                .setExecutor((sender, command, label, args) -> {
                    send(sender, args);
                    return true;
                });
        Objects.requireNonNull(plugin.getCommand("문자함"), "plugin.yml에 없는 명령: 문자함")
                .setExecutor((sender, command, label, args) -> {
                    inbox(sender);
                    return true;
                });
        plugin.getServer().getScheduler().runTaskTimerAsynchronously(plugin, this::purge, 20L * 60, PURGE_PERIOD_TICKS);
    }

    private void purge() {
        try (var c = database.getConnection()) {
            int removed = storage.purge(c, System.currentTimeMillis() - settings.keep().toMillis());
            if (removed > 0) {
                plugin.getLogger().info("보관 기간이 지난 문자 " + removed + "개를 지웠습니다.");
            }
        } catch (Exception e) {
            plugin.getLogger().warning("지난 문자를 지우지 못했습니다 (다음 주기에 다시): " + e);
        }
    }

    // ---------------------------------------------------------------- 연락처

    private void contacts(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "common.player-only");
            return;
        }
        if (args.length == 0) {
            list(player);
            return;
        }
        if (args.length != 2 || !List.of("추가", "삭제", "차단", "차단해제").contains(args[0])) {
            messages.send(player, "phone.contacts.usage");
            return;
        }
        var target = target(player, args[1]);
        if (target.isEmpty()) {
            return;
        }
        var me = player.getUniqueId();
        var other = target.get().getUniqueId();
        var name = name(target.get());
        long now = System.currentTimeMillis();
        String action = args[0];
        tasks.run(player, c -> switch (action) {
            case "추가" -> switch (storage.addContact(c, me, other, settings.maxContacts(), now)) {
                case ADDED -> "phone.contacts.added";
                case ALREADY -> "phone.contacts.already";
                case FULL -> "phone.contacts.full";
                case BLOCKED -> "phone.contacts.is-blocked";
            };
            case "삭제" -> storage.removeContact(c, me, other) ? "phone.contacts.removed" : "phone.contacts.not-found";
            case "차단" -> storage.block(c, me, other, now) ? "phone.contacts.blocked" : "phone.contacts.already-blocked";
            default -> storage.unblock(c, me, other) ? "phone.contacts.unblocked" : "phone.contacts.not-blocked";
        }, key -> {
            changed(me);
            messages.result(player, key, "name", name, "max", settings.maxContacts());
        }, () -> messages.send(player, "phone.unavailable"));
    }

    /** 프로필 창의 연락처 추가. 결과를 화면이 보여 주므로 여기서는 안내하지 않는다. */
    public void add(Player player, UUID other, Consumer<PhoneStorage.Add> done, Runnable failed) {
        var me = player.getUniqueId();
        tasks.run(player, c -> storage.addContact(c, me, other, settings.maxContacts(), System.currentTimeMillis()), result -> {
            changed(me);
            done.accept(result);
        }, failed);
    }

    /** 이미 연락처에 있는 사람인가. 접속할 때 읽어 둔 값을 본다. 아직 읽지 못했으면 false. */
    public boolean has(UUID me, UUID other) {
        var view = views.get(me);
        return view != null && view.contacts().contains(other);
    }

    private void list(Player player) {
        var me = player.getUniqueId();
        tasks.run(player, c -> storage.contacts(c, me), all -> {
            var shown = sorted(all.stream().filter(contact -> !contact.blocked()).map(PhoneStorage.Contact::contact).toList());
            var blocked = all.stream().filter(PhoneStorage.Contact::blocked)
                    .map(contact -> name(plugin.getServer().getOfflinePlayer(contact.contact()))).toList();
            messages.send(player, "phone.contacts.header", "count", shown.size(), "max", settings.maxContacts());
            if (shown.isEmpty()) {
                messages.send(player, "phone.contacts.empty");
            }
            for (var contact : shown) {
                messages.send(player, online(contact) ? "phone.contacts.line-online" : "phone.contacts.line",
                        "name", name(plugin.getServer().getOfflinePlayer(contact)));
            }
            if (!blocked.isEmpty()) {
                messages.send(player, "phone.contacts.blocked-line", "names", String.join(", ", blocked));
            }
        }, () -> messages.send(player, "phone.unavailable"));
    }

    // ---------------------------------------------------------------- 문자

    private void send(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "common.player-only");
            return;
        }
        if (args.length < 2) {
            messages.send(player, "phone.sms.usage");
            return;
        }
        if (args.length == 2 && args[0].equals(WRITE)) {
            startDraft(player, args[1]);
            return;
        }
        if (args.length == 2 && args[0].equals(MARK_READ)) {
            markShownRead(player, args[1]);
            return;
        }
        var text = String.join(" ", Arrays.copyOfRange(args, 1, args.length));
        target(player, args[0]).ifPresent(target -> {
            // 직접 보냈으면 쓰던 문자는 끝났다. 남겨 두면 다음 공개 채팅이 문자로 나간다.
            drafts.remove(player.getUniqueId());
            deliver(player, target, text);
        });
    }

    /** 다음 채팅 한 줄을 이 사람에게 보낸다. 다시 부르면 상대가 바뀐다. */
    private void startDraft(Player player, String name) {
        target(player, name).ifPresent(target -> {
            var draft = new Draft(target.getUniqueId(), System.nanoTime());
            drafts.put(player.getUniqueId(), draft);
            messages.send(player, "phone.sms.write", "name", name(target), "cancel", CANCEL,
                    "seconds", DRAFT_SECONDS);
            // 끝났음을 알리지 않으면 늦게 쓴 문자가 공개 채팅으로 나간다.
            plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
                if (drafts.remove(player.getUniqueId(), draft)) {
                    messages.send(player, "phone.sms.write-expired");
                }
            }, DRAFT_SECONDS * 20);
        });
    }

    /** 문자 쓰는 중의 채팅은 공개 채팅·무전으로 가지 않게 먼저 가져온다. 기절하면 쓰던 문자를 버리고 기절 채팅 규칙을 따른다. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onChat(AsyncChatEvent event) {
        var player = event.getPlayer();
        var draft = drafts.remove(player.getUniqueId());
        if (draft == null || silenced.test(player.getUniqueId())) {
            return;
        }
        event.setCancelled(true);
        var text = PlainTextComponentSerializer.plainText().serialize(event.message()).strip();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (!player.isOnline()) {
                return;
            }
            if (text.equals(CANCEL)) {
                messages.send(player, "phone.sms.write-cancelled");
                return;
            }
            deliver(player, plugin.getServer().getOfflinePlayer(draft.to()), text);
        });
    }

    /** 폰 화면이 보여 준 번호의 문자를 읽음으로 바꾼다. 화면이 부르므로 안내하지 않는다. */
    private void markShownRead(Player player, String number) {
        var me = player.getUniqueId();
        var view = views.get(me);
        int index = number.matches("\\d{1,2}") ? Integer.parseInt(number) : 0;
        if (view == null || index < 1 || index > view.recent().size() || view.recent().get(index - 1).read()) {
            return;
        }
        long id = view.recent().get(index - 1).id();
        tasks.run(player, c -> {
            storage.markRead(c, me, List.of(id), System.currentTimeMillis());
            return null;
        }, ignored -> changed(me), () -> plugin.getLogger().warning("문자 읽음을 저장하지 못했습니다: " + me + " " + id));
    }

    private void deliver(Player player, OfflinePlayer target, String raw) {
        var body = rules.clean(raw);
        if (body.isEmpty()) {
            messages.send(player, "phone.sms.too-long", "max", rules.maxLength());
            return;
        }
        long now = System.currentTimeMillis();
        var me = player.getUniqueId();
        if (!rules.tryAcquire(me, now)) {
            messages.send(player, "phone.sms.too-fast", "count", settings.perMinute());
            return;
        }
        var to = target.getUniqueId();
        var toName = name(target);
        var text = body.get();
        tasks.run(player, c -> JdbcTransaction.run(c, tx -> storage.blocked(tx, to, me) ? -1L
                : storage.send(tx, me, to, text, now, settings.maxStored())), id -> {
            if (id < 0) {
                messages.send(player, "phone.sms.refused", "name", toName);
                return;
            }
            messages.send(player, "phone.sms.sent", "name", toName, "body", text);
            var receiver = plugin.getServer().getPlayer(to);
            if (receiver == null) {
                return;
            }
            // 접속 중이면 바로 보여 주고 읽음으로 남긴다.
            messages.send(receiver, "phone.sms.received", "name", player.getName(), "body", text);
            tasks.run(to, c -> {
                storage.markRead(c, to, List.of(id), System.currentTimeMillis());
                return null;
            }, ignored -> changed(to), () -> { });
        }, () -> messages.send(player, "phone.unavailable"));
    }

    /** 읽지 않은 문자가 있으면 오래된 것부터 한 쪽을 보여 주고 읽음 처리한다. 없으면 최근 문자 한 쪽. */
    private void inbox(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "common.player-only");
            return;
        }
        var me = player.getUniqueId();
        record Page(List<PhoneStorage.Message> messages, boolean unread, int left) {}
        tasks.run(player, c -> {
            var unread = storage.unreadOldest(c, me, INBOX_PAGE);
            if (unread.isEmpty()) {
                return new Page(storage.recent(c, me, INBOX_PAGE), false, 0);
            }
            storage.markRead(c, me, unread.stream().map(PhoneStorage.Message::id).toList(), System.currentTimeMillis());
            return new Page(unread, true, storage.unread(c, me));
        }, page -> {
            changed(me);
            if (page.messages().isEmpty()) {
                messages.send(player, "phone.sms.inbox-empty");
                return;
            }
            messages.send(player, page.unread() ? "phone.sms.inbox-unread" : "phone.sms.inbox-recent",
                    "count", page.messages().size());
            var lines = page.unread() ? page.messages() : page.messages().reversed();
            for (var message : lines) {
                messages.send(player, "phone.sms.inbox-line",
                        "time", TIME.format(Instant.ofEpochMilli(message.createdAt()).atZone(zone)),
                        "name", name(plugin.getServer().getOfflinePlayer(message.sender())), "body", message.body());
            }
            if (page.left() > 0) {
                messages.send(player, "phone.sms.inbox-more", "count", page.left());
            }
        }, () -> messages.send(player, "phone.unavailable"));
    }

    // ---------------------------------------------------------------- 접속·상태 값

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        var id = event.getPlayer().getUniqueId();
        refresh(id);
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            var player = plugin.getServer().getPlayer(id);
            if (player == null) {
                return;
            }
            tasks.run(player, c -> storage.unread(c, id), count -> {
                if (count > 0) {
                    messages.send(player, "phone.sms.unread-notice", "count", count);
                }
            }, () -> { });
        }, 40L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        var id = event.getPlayer().getUniqueId();
        views.remove(id);
        changed.remove(id);
        drafts.remove(id);
        rules.forget(id);
    }

    /**
     * params 전체({@code phone_...}, {@code badge_sms}): {@code phone_unread}(= {@code badge_sms}), {@code phone_contact_count},
     * {@code phone_contact_<n>}(이름), {@code phone_contact_<n>_online}(true/false). 접속 중 먼저, 이름순. 차단한 사람은
     * {@code phone_blocked_count}, {@code phone_blocked_<n>}(이름순). 모르는 키는 null.
     * 최근 받은 문자는 {@code sms_count}(보관 수), {@code sms_<1~4>_from|time|read|line_<1~3>}(1이 가장 새것).
     * 3초 캐시라 바뀐 직후 몇 초 늦을 수 있다.
     */
    public String placeholder(OfflinePlayer player, String params) {
        if (params.startsWith("sms_")) {
            return smsValue(player.getUniqueId(), params.substring("sms_".length()));
        }
        // 폰 배지 %shktown_badge_sms%는 읽지 않은 문자 수와 같다.
        var key = params.equals("badge_sms") ? "unread" : params.substring("phone_".length());
        if (!key.equals("unread") && !key.startsWith("contact_") && !key.startsWith("blocked_")) {
            return null;
        }
        var id = player.getUniqueId();
        var view = view(id);
        if (view == null) {
            return "";
        }
        if (key.equals("unread")) {
            return String.valueOf(view.unread());
        }
        if (key.equals("contact_count")) {
            return String.valueOf(view.contacts().size());
        }
        if (key.equals("blocked_count")) {
            return String.valueOf(view.blocked().size());
        }
        boolean blocked = key.startsWith("blocked_");
        var rest = key.substring(key.indexOf('_') + 1);
        boolean onlineKey = !blocked && rest.endsWith("_online");
        if (onlineKey) {
            rest = rest.substring(0, rest.length() - "_online".length());
        }
        int index;
        try {
            index = Integer.parseInt(rest);
        } catch (NumberFormatException e) {
            return null;
        }
        var contacts = blocked ? view.blocked().stream().sorted(byName()).toList() : sorted(view.contacts());
        if (index < 1 || index > contacts.size()) {
            return index >= 1 ? "" : null;
        }
        var contact = contacts.get(index - 1);
        return onlineKey ? String.valueOf(online(contact)) : name(plugin.getServer().getOfflinePlayer(contact));
    }

    private String smsValue(UUID id, String key) {
        var view = view(id);
        if (key.equals("count")) {
            return view == null ? "" : String.valueOf(view.stored());
        }
        var parts = key.split("_", 2);
        if (parts.length != 2 || !parts[0].matches("[1-" + SCREEN_MESSAGES + "]")
                || !parts[1].matches("from|time|read|line_[1-" + SCREEN_LINES + "]")) {
            return null;
        }
        int index = Integer.parseInt(parts[0]);
        if (view == null || index > view.recent().size()) {
            return "";
        }
        var message = view.recent().get(index - 1);
        return switch (parts[1]) {
            case "from" -> name(plugin.getServer().getOfflinePlayer(message.sender()));
            case "time" -> screenTime(message.createdAt());
            case "read" -> String.valueOf(message.read());
            default -> PhoneText.line(message.body(), SCREEN_LINES, parts[1].charAt(parts[1].length() - 1) - '0');
        };
    }

    /** 화면 칸이 좁아 오늘 온 문자는 시각, 그 전 문자는 날짜만 보인다. */
    private String screenTime(long at) {
        var time = Instant.ofEpochMilli(at).atZone(zone);
        return (time.toLocalDate().equals(java.time.LocalDate.now(zone)) ? TODAY : EARLIER).format(time);
    }

    /** 캐시된 값. 오래됐으면 새로 읽기를 예약한다. 처음이면 null. */
    private View view(UUID id) {
        var view = views.get(id);
        if (view == null || System.currentTimeMillis() - view.readAt() > FRESH_MILLIS) {
            refresh(id);
        }
        return view;
    }

    /** 방금 바뀐 값을 다시 읽는다. 읽던 중이면 옛 값일 수 있어 끝난 뒤 한 번 더 읽는다. 메인 스레드. */
    private void changed(UUID id) {
        if (reading.contains(id)) {
            changed.add(id);
        } else {
            refresh(id);
        }
    }

    private void refresh(UUID id) {
        if (!plugin.getServer().isPrimaryThread()) {
            // PlaceholderAPI를 비동기로 부르는 플러그인(HUD 등)도 있다. 읽기 예약은 메인 스레드에서 한다.
            plugin.getServer().getScheduler().runTask(plugin, () -> refresh(id));
            return;
        }
        if (plugin.getServer().getPlayer(id) == null || !reading.add(id)) {
            return;
        }
        try {
            tasks.run(id, c -> {
                var split = storage.contacts(c, id).stream().collect(Collectors.partitioningBy(PhoneStorage.Contact::blocked,
                        Collectors.mapping(PhoneStorage.Contact::contact, Collectors.toList())));
                return new View(split.get(false), split.get(true), storage.unread(c, id), storage.count(c, id),
                        storage.recent(c, id, SCREEN_MESSAGES), System.currentTimeMillis());
            }, view -> {
                reading.remove(id);
                var player = plugin.getServer().getPlayer(id);
                if (player == null) {
                    return;
                }
                if (!view.sameAs(views.put(id, view))) {
                    screen.redraw(player);
                }
                if (changed.remove(id)) {
                    refresh(id);
                }
            }, () -> {
                reading.remove(id);
                changed.remove(id);
            });
        } catch (RuntimeException e) {
            reading.remove(id);
            throw e;
        }
    }

    // ---------------------------------------------------------------- 도우미

    private List<UUID> sorted(List<UUID> contacts) {
        return contacts.stream().sorted(Comparator.comparing((UUID contact) -> !online(contact)).thenComparing(byName())).toList();
    }

    private Comparator<UUID> byName() {
        return Comparator.comparing(id -> name(plugin.getServer().getOfflinePlayer(id)), String.CASE_INSENSITIVE_ORDER);
    }

    private boolean online(UUID player) {
        return plugin.getServer().getPlayer(player) != null;
    }

    private static String name(OfflinePlayer player) {
        var name = player.getName();
        return name != null ? name : player.getUniqueId().toString().substring(0, 8);
    }

    /** 접속한 적 있는 다른 플레이어. 아니면 안내하고 비어 있다. */
    private Optional<OfflinePlayer> target(Player player, String name) {
        OfflinePlayer target = plugin.getServer().getPlayerExact(name);
        if (target == null) {
            target = plugin.getServer().getOfflinePlayerIfCached(name);
        }
        if (target == null || !(target.isOnline() || target.hasPlayedBefore())) {
            messages.send(player, "phone.unknown-player", "name", name);
            return Optional.empty();
        }
        if (target.getUniqueId().equals(player.getUniqueId())) {
            messages.send(player, "phone.self");
            return Optional.empty();
        }
        return Optional.of(target);
    }
}
