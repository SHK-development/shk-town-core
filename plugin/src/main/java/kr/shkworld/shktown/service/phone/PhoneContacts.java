package kr.shkworld.shktown.service.phone;

import kr.shkworld.shktown.core.phone.SmsRules;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.phone.PhoneStorage;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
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
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 폰 연락처·문자 앱 (contacts.md, 시험적 임시안). 명령 {@code /연락처 [추가|삭제|차단|차단해제 <플레이어>]},
 * {@code /문자 <플레이어> <내용>}, {@code /문자함}, 상태 값 {@code %shktown_phone_*%}.
 *
 * <p>운영진 열람·신고 기능은 두지 않는다 (CONTACTS-REQ-008). 문자는 보관 기간이 지나면 지운다.
 */
public final class PhoneContacts implements Listener {
    /** 운영 임시값 (contacts.md CONTACTS-REQ-001·004·005). */
    public record Settings(int maxContacts, int maxStored, Duration keep, int maxLength, int perMinute) {}

    private record View(List<UUID> contacts, int unread, long readAt) {}

    private static final int INBOX_PAGE = 10;
    private static final long FRESH_MILLIS = 3_000;
    private static final long PURGE_PERIOD_TICKS = 20L * 60 * 60;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    private final JavaPlugin plugin;
    private final DataSource database;
    private final PlayerTasks tasks;
    private final PhoneStorage storage;
    private final Messages messages;
    private final Settings settings;
    private final SmsRules rules;
    private final ZoneId zone;
    private final Map<UUID, View> views = new ConcurrentHashMap<>();
    private final Set<UUID> reading = ConcurrentHashMap.newKeySet();

    public PhoneContacts(JavaPlugin plugin, DataSource database, PlayerTasks tasks, PhoneStorage storage,
                         Messages messages, Settings settings, ZoneId zone) {
        this.plugin = plugin;
        this.database = database;
        this.tasks = tasks;
        this.storage = storage;
        this.messages = messages;
        this.settings = settings;
        this.rules = new SmsRules(settings.maxLength(), settings.perMinute());
        this.zone = zone;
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
            sender.sendMessage(messages.get("common.player-only"));
            return;
        }
        if (args.length == 0) {
            list(player);
            return;
        }
        if (args.length != 2 || !List.of("추가", "삭제", "차단", "차단해제").contains(args[0])) {
            player.sendMessage(messages.get("phone.contacts.usage"));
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
            views.remove(me);
            player.sendMessage(messages.get(key, "name", name, "max", settings.maxContacts()));
        }, () -> player.sendMessage(messages.get("phone.unavailable")));
    }

    private void list(Player player) {
        var me = player.getUniqueId();
        tasks.run(player, c -> storage.contacts(c, me), all -> {
            var shown = sorted(all.stream().filter(contact -> !contact.blocked()).map(PhoneStorage.Contact::contact).toList());
            var blocked = all.stream().filter(PhoneStorage.Contact::blocked)
                    .map(contact -> name(plugin.getServer().getOfflinePlayer(contact.contact()))).toList();
            player.sendMessage(messages.get("phone.contacts.header", "count", shown.size(), "max", settings.maxContacts()));
            if (shown.isEmpty()) {
                player.sendMessage(messages.get("phone.contacts.empty"));
            }
            for (var contact : shown) {
                player.sendMessage(messages.get(online(contact) ? "phone.contacts.line-online" : "phone.contacts.line",
                        "name", name(plugin.getServer().getOfflinePlayer(contact))));
            }
            if (!blocked.isEmpty()) {
                player.sendMessage(messages.get("phone.contacts.blocked-line", "names", String.join(", ", blocked)));
            }
        }, () -> player.sendMessage(messages.get("phone.unavailable")));
    }

    // ---------------------------------------------------------------- 문자

    private void send(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(messages.get("common.player-only"));
            return;
        }
        if (args.length < 2) {
            player.sendMessage(messages.get("phone.sms.usage"));
            return;
        }
        var body = rules.clean(String.join(" ", Arrays.copyOfRange(args, 1, args.length)));
        if (body.isEmpty()) {
            player.sendMessage(messages.get("phone.sms.too-long", "max", rules.maxLength()));
            return;
        }
        var target = target(player, args[0]);
        if (target.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        var me = player.getUniqueId();
        if (!rules.tryAcquire(me, now)) {
            player.sendMessage(messages.get("phone.sms.too-fast", "count", settings.perMinute()));
            return;
        }
        var to = target.get().getUniqueId();
        var toName = name(target.get());
        var text = body.get();
        tasks.run(player, c -> JdbcTransaction.run(c, tx -> storage.blocked(tx, to, me) ? -1L
                : storage.send(tx, me, to, text, now, settings.maxStored())), id -> {
            if (id < 0) {
                player.sendMessage(messages.get("phone.sms.refused", "name", toName));
                return;
            }
            player.sendMessage(messages.get("phone.sms.sent", "name", toName, "body", text));
            var receiver = plugin.getServer().getPlayer(to);
            if (receiver == null) {
                return;
            }
            // 접속 중이면 바로 보여 주고 읽음으로 남긴다.
            receiver.sendMessage(messages.get("phone.sms.received", "name", player.getName(), "body", text));
            tasks.run(to, c -> {
                storage.markRead(c, to, List.of(id), System.currentTimeMillis());
                return null;
            }, ignored -> views.remove(to), () -> { });
        }, () -> player.sendMessage(messages.get("phone.unavailable")));
    }

    /** 읽지 않은 문자가 있으면 오래된 것부터 한 쪽을 보여 주고 읽음 처리한다. 없으면 최근 문자 한 쪽. */
    private void inbox(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(messages.get("common.player-only"));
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
            views.remove(me);
            if (page.messages().isEmpty()) {
                player.sendMessage(messages.get("phone.sms.inbox-empty"));
                return;
            }
            player.sendMessage(messages.get(page.unread() ? "phone.sms.inbox-unread" : "phone.sms.inbox-recent",
                    "count", page.messages().size()));
            var lines = page.unread() ? page.messages() : page.messages().reversed();
            for (var message : lines) {
                player.sendMessage(messages.get("phone.sms.inbox-line",
                        "time", TIME.format(Instant.ofEpochMilli(message.createdAt()).atZone(zone)),
                        "name", name(plugin.getServer().getOfflinePlayer(message.sender())), "body", message.body()));
            }
            if (page.left() > 0) {
                player.sendMessage(messages.get("phone.sms.inbox-more", "count", page.left()));
            }
        }, () -> player.sendMessage(messages.get("phone.unavailable")));
    }

    // ---------------------------------------------------------------- 접속·상태 값

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        var id = event.getPlayer().getUniqueId();
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            var player = plugin.getServer().getPlayer(id);
            if (player == null) {
                return;
            }
            tasks.run(player, c -> storage.unread(c, id), count -> {
                if (count > 0) {
                    player.sendMessage(messages.get("phone.sms.unread-notice", "count", count));
                }
            }, () -> { });
        }, 40L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        var id = event.getPlayer().getUniqueId();
        views.remove(id);
        rules.forget(id);
    }

    /**
     * params 전체({@code phone_...}, {@code badge_sms}): {@code phone_unread}(= {@code badge_sms}), {@code phone_contact_count},
     * {@code phone_contact_<n>}(이름), {@code phone_contact_<n>_online}(true/false). 접속 중 먼저, 이름순. 모르는 키는 null.
     * 3초 캐시라 바뀐 직후 몇 초 늦을 수 있다.
     */
    public String placeholder(OfflinePlayer player, String params) {
        // 폰 배지 %shktown_badge_sms%는 읽지 않은 문자 수와 같다.
        var key = params.equals("badge_sms") ? "unread" : params.substring("phone_".length());
        if (!key.equals("unread") && !key.startsWith("contact_")) {
            return null;
        }
        var id = player.getUniqueId();
        var view = views.get(id);
        if (view == null || System.currentTimeMillis() - view.readAt() > FRESH_MILLIS) {
            refresh(id);
        }
        if (view == null) {
            return "";
        }
        if (key.equals("unread")) {
            return String.valueOf(view.unread());
        }
        if (key.equals("contact_count")) {
            return String.valueOf(view.contacts().size());
        }
        var rest = key.substring("contact_".length());
        boolean onlineKey = rest.endsWith("_online");
        if (onlineKey) {
            rest = rest.substring(0, rest.length() - "_online".length());
        }
        int index;
        try {
            index = Integer.parseInt(rest);
        } catch (NumberFormatException e) {
            return null;
        }
        var contacts = sorted(view.contacts());
        if (index < 1 || index > contacts.size()) {
            return index >= 1 ? "" : null;
        }
        var contact = contacts.get(index - 1);
        return onlineKey ? String.valueOf(online(contact)) : name(plugin.getServer().getOfflinePlayer(contact));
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
            tasks.run(id, c -> new View(storage.contacts(c, id).stream().filter(contact -> !contact.blocked())
                    .map(PhoneStorage.Contact::contact).toList(), storage.unread(c, id), System.currentTimeMillis()), view -> {
                reading.remove(id);
                if (plugin.getServer().getPlayer(id) != null) {
                    views.put(id, view);
                }
            }, () -> reading.remove(id));
        } catch (RuntimeException e) {
            reading.remove(id);
            throw e;
        }
    }

    // ---------------------------------------------------------------- 도우미

    private List<UUID> sorted(List<UUID> contacts) {
        return contacts.stream().sorted(Comparator.comparing((UUID contact) -> !online(contact))
                .thenComparing(contact -> name(plugin.getServer().getOfflinePlayer(contact)), String.CASE_INSENSITIVE_ORDER))
                .toList();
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
            player.sendMessage(messages.get("phone.unknown-player", "name", name));
            return Optional.empty();
        }
        if (target.getUniqueId().equals(player.getUniqueId())) {
            player.sendMessage(messages.get("phone.self"));
            return Optional.empty();
        }
        return Optional.of(target);
    }
}
