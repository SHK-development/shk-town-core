package kr.shkworld.shktown.service.living;

import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.living.slaughter.PenPool;
import kr.shkworld.shktown.core.living.slaughter.SlaughterEntryPlan;
import kr.shkworld.shktown.core.living.slaughter.SlaughterRules;
import kr.shkworld.shktown.core.living.slaughter.SlaughterSession;
import kr.shkworld.shktown.core.living.slaughter.SlaughterSession.End;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.integration.mythicmobs.MythicSpawner;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.persistence.living.SlaughterStorage;
import kr.shkworld.shktown.persistence.living.SlaughterStorage.Entry;
import kr.shkworld.shktown.task.PlayerTasks;
import net.milkbowl.vault.economy.Economy;
import kr.shkworld.shktown.listener.living.Visuals;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.inventory.ItemStack;
import java.util.logging.Level;

/**
 * 도축장 (slaughter.md 5장): 입장권 구매, 입장(우리 배정 → 비동기 입장권·횟수 차감 → 텔레포트·동물 생성), 세션 타이머,
 * 처치 보상, 최소 가상 체력, 종료 처리. 세션 상태는 메인 스레드 메모리에만 둔다 (크래시 시 환불 없음, 기획 §3.라.e).
 * 이벤트 연결은 {@link kr.shkworld.shktown.listener.living.SlaughterListener}.
 */
public final class SlaughterModule {
    /** 우리 동물 생성 위치에서 이만큼 벗어나면 이탈(LEFT)로 본다. */
    static final double LEAVE_DISTANCE = 48;
    /** 생성 전 남은 동물을 치우는 반경. */
    static final double CLEANUP_RADIUS = 24;
    /** 운영진 도전권 지급 한 번의 최대 수량 (오타 방지). */
    static final int MAX_GRANT = 100;
    /** 추가 입장권 한 번의 최대 구매 수량 (오타 방지). */
    static final int MAX_EXTRA = 64;

    private final JavaPlugin plugin;
    private final SlaughterRules rules;
    private final SlaughterStorage storage;
    private final LifeLicenseRepository licenses;
    private final PlayerTasks tasks;
    private final ServiceGate gate;
    private final Messages messages;
    private kr.shkworld.shktown.core.common.Preferences preferences = kr.shkworld.shktown.core.common.Preferences.DEFAULTS;
    /** 버프 값을 읽는 창구 (COOK-REQ-040~041). 능력치 기능이 꺼졌으면 NONE. 판정하는 순간 읽는다. */
    private kr.shkworld.shktown.core.vitals.BuffLookup buffs = kr.shkworld.shktown.core.vitals.BuffLookup.NONE;
    /** 영수증 결제를 쓸 수 없으면 null (기존 출금 경로). */
    private kr.shkworld.shktown.service.economy.ItemPurchases purchases;
    private String currency = "";

    public void purchases(kr.shkworld.shktown.service.economy.ItemPurchases purchases, String currency) {
        this.purchases = purchases;
        this.currency = currency;
    }
    private final Visuals visuals;
    private final SlaughterPresentation look;
    private final PenPool pens;
    private final Set<String> tags = new HashSet<>();

    /** 진행 중 세션. 플레이어 → 세션, 세션 ID → 세션. 동물은 엔티티 PDC의 세션 ID·소유자로 찾는다 (위치 판정 없음). */
    private final Map<UUID, Active> byPlayer = new HashMap<>();
    private final Map<UUID, Active> bySession = new HashMap<>();
    private final NamespacedKey sessionKey;
    private final NamespacedKey ownerKey;

    private static final class Active {
        final SlaughterSession session;
        final int grade;
        int expected;
        boolean hinting;
        /** 마지막 동물을 잡고 퇴장 이동을 기다리는 중 (세션은 아직 끝나지 않았다). 중복 완료를 막는다. */
        boolean completing;
        /** 아직 끝나지 않은 경험치 저장 수. 0이 돼야 퇴장 이동을 한다. */
        int pendingRewards;
        BukkitTask countdown;
        /** 마지막 공격 전에 미리 굴려 공간을 검증한 처치 보상 (동물 UUID → 보상). 확정 시 같은 값을 지급한다. */
        final java.util.Map<UUID, java.util.Map<String, Integer>> rolled = new java.util.HashMap<>();
        /** 입장할 때의 공통 가상 체력. 세션이 끝나면 이 값으로 되돌린다(임시, 아래 end 참고). */
        final double entryHealth;

        Active(SlaughterSession session, int grade, double entryHealth) {
            this.session = session;
            this.grade = grade;
            this.entryHealth = entryHealth;
        }
    }

    /** 서버 공통 가상 체력 (POL-048). 도축 피해는 이 값을 깎고 공통 체력 HUD가 보여 준다 (SLAUGHTER-DEC-013·014). */
    private kr.shkworld.shktown.service.health.VirtualHealth health;

    /** 즉사 처리: 서버 공통 사망(페널티·병원 부활). 없으면 퇴장 위치로만 보낸다(공통 체력이 꺼진 경우). */
    private java.util.function.Consumer<Player> deathHandler;

    public void deathHandler(java.util.function.Consumer<Player> handler) {
        this.deathHandler = handler;
    }

    public void virtualHealth(kr.shkworld.shktown.service.health.VirtualHealth health) {
        this.health = health;
    }

    /** BetterHud 도축 전용 팝업 (UI-23, 서버 tools/ui/gen_slaughter_hud.py). 남은 시간·처치 수를 보여 준다. */
    static final String HUD_POPUP = "shk_slaughter";

    /**
     * 도축 HUD 값 (`%shktown_slaughter_*%`). 메인 스레드가 세션 상태가 바뀔 때마다 불변 Map으로 바꿔 넣고
     * BetterHud·PlaceholderAPI 스레드는 읽기만 한다. 세션이 없으면 비어 있다(값 없음 = 빈 문자열).
     * 체력은 공통 가상 체력(`%shktown_health_*%`, {@link kr.shkworld.shktown.service.health.VirtualHealth})이 맡는다.
     */
    private final Map<UUID, Map<String, String>> hudValues = new java.util.concurrent.ConcurrentHashMap<>();
    /** 도축 팝업을 띄운 플레이어 (메인 스레드). 이들은 액션바에 진행 상태를 중복 표시하지 않는다. */
    private final java.util.Set<UUID> hudShown = new java.util.HashSet<>();

    /** HUD 값 하나. 세션이 없거나 모르는 키면 빈 문자열. 어느 스레드에서 불러도 된다. */
    public String hudValue(UUID player, String key) {
        return hudValues.getOrDefault(player, Map.of()).getOrDefault(key, "");
    }

    /** 버프 연동. 지정하지 않으면 버프 없음. */
    public void buffs(kr.shkworld.shktown.core.vitals.BuffLookup buffs) {
        this.buffs = buffs == null ? kr.shkworld.shktown.core.vitals.BuffLookup.NONE : buffs;
    }

    /** 처치 보상 판정. 고기 추가 확률에 기본 산출물 추가 버프를 더해 판정하는 순간의 값으로 한 번 굴린다 (COOK-REQ-040). */
    private Map<String, Integer> rollRewards(SlaughterRules.Animal animal, int grade,
                                             UUID player) {
        return rules.rewards(animal, grade, buffs.total(player,
                kr.shkworld.shktown.core.vitals.BuffEffect.EXTRA_SLAUGHTER), ThreadLocalRandom.current());
    }

    /** 개인 설정(효과음·힌트)을 읽을 곳. 지정하지 않으면 기본값(켜짐). */
    public void preferences(kr.shkworld.shktown.core.common.Preferences preferences) {
        this.preferences = preferences;
    }

    public SlaughterModule(JavaPlugin plugin, SlaughterRules rules, SlaughterStorage storage, LifeLicenseRepository licenses,
                           PlayerTasks tasks, ServiceGate gate, Messages messages, Visuals visuals,
                           SlaughterPresentation look) {
        this.plugin = plugin;
        this.visuals = visuals;
        this.look = look;
        this.rules = rules;
        this.storage = storage;
        this.licenses = licenses;
        this.tasks = tasks;
        this.gate = gate;
        this.messages = messages;
        this.pens = new PenPool(rules.pens());
        this.sessionKey = new NamespacedKey(plugin, "slaughter_session");
        this.ownerKey = new NamespacedKey(plugin, "slaughter_owner");
        rules.animals().values().forEach(animal -> tags.add(animal.tag()));
    }

    /** 보상 아이템이 모두 있는지 확인한다. 없으면 예외 (도축장만 꺼짐). */
    public void verifyItems() {
        for (var animal : rules.animals().values()) {
            CustomItems.create(animal.meat(), 1);
            animal.byProducts().forEach(product -> CustomItems.create(product.item(), 1));
        }
        SlaughterExtraTickets.create(1);
        for (var pen : rules.pens()) {
            if (plugin.getServer().getWorld(pen.world()) == null) {
                throw new IllegalStateException("도축 우리의 월드가 없습니다: " + pen.id() + " → " + pen.world());
            }
        }
        if (rules.pens().isEmpty()) {
            plugin.getLogger().warning("도축 우리(skinning.yml pens)가 없어 도축장에 입장할 수 없습니다.");
        }
    }

    public void start() {
        for (var world : plugin.getServer().getWorlds()) {
            removeOrphans(world.getEntities());
        }
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 20, 20);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::hintTick, 10, 5);
    }

    // ---------- /도축장 ----------

    public void command(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(messages.get("common.player-only"));
            return;
        }
        if (!gate.accepting()) {
            sender.sendMessage(gate.refusal());
            return;
        }
        if (args.length == 1 && args[0].equals("나가기")) {
            var active = byPlayer.get(player.getUniqueId());
            if (active == null) {
                player.sendMessage(messages.get("living.slaughter.not-in-session"));
            } else {
                end(active, End.LEFT);
            }
            return;
        }
        if (tasks.busy(player.getUniqueId())) {
            sender.sendMessage(messages.get("common.busy"));
            return;
        }
        if (args.length == 0 || (args.length == 1 && args[0].equals("정보"))) {
            info(player);
        } else if (args[0].equals("입장권구매") && (args.length == 2 || args.length == 3)) {
            buyTickets(player, args[1], args.length == 3 ? args[2] : "1");
        } else if (args[0].equals("입장") && args.length == 2) {
            enter(player, args[1]);
        } else {
            player.sendMessage(messages.get("living.slaughter.usage"));
        }
    }

    private void info(Player player) {
        var id = player.getUniqueId();
        long day = today();
        tasks.run(player, connection -> storage.wallet(connection, id, day), wallet -> {
            player.sendMessage(messages.get("living.slaughter.info", "tickets", SlaughterTickets.owned(player),
                    "passes", SlaughterEntryPlan.displayedPasses(wallet.passes(), SlaughterExtraTickets.owned(player)),
                    "entries", wallet.entriesToday(), "entry-limit", rules.dailyEntries(),
                    "bought", wallet.basicBoughtToday(), "buy-limit", rules.tickets().basicDaily()));
            for (var animal : rules.animals().values()) {
                player.sendMessage(messages.get("living.slaughter.info-pen", "pen", animal.name(),
                        "tickets", animal.tickets(), "free", pens.free(animal.key())));
            }
        }, () -> unavailable(player));
    }

    private void buyTickets(Player player, String kind, String amountText) {
        boolean basic;
        if (kind.equals("기본")) {
            basic = true;
        } else if (kind.equals("추가")) {
            basic = false;
        } else {
            player.sendMessage(messages.get("living.slaughter.usage"));
            return;
        }
        int amount;
        try {
            amount = Integer.parseInt(amountText);
        } catch (NumberFormatException error) {
            amount = 0;
        }
        int max = basic ? rules.tickets().basicDaily() : MAX_EXTRA;
        if (amount < 1 || amount > max) {
            player.sendMessage(messages.get("living.slaughter.ticket-amount", "max", max));
            return;
        }
        if (!SlaughterTickets.hasRoom(player, amount)) {
            player.sendMessage(messages.get("living.slaughter.ticket-no-space"));
            return;
        }
        long price = (long) amount * (basic ? rules.tickets().basicPrice() : rules.tickets().extraPrice());
        Economy economy;
        try {
            economy = economy();
        } catch (IllegalStateException error) {
            player.sendMessage(error.getMessage());
            return;
        }
        if (!economy.has(player, price)) {
            player.sendMessage(messages.get("living.slaughter.ticket-no-money", "price", price));
            return;
        }
        // POL-087 (D-021 A): 영수증 결제를 쓸 수 없으면 기록 없는 직접 출금으로 팔지 않는다 (일일 구매 기록 전에 거절).
        if (!kr.shkworld.shktown.service.economy.ItemPurchases.usable(purchases)) {
            player.sendMessage(messages.get("common.purchase-unavailable"));
            return;
        }
        var id = player.getUniqueId();
        long day = today();
        int count = amount;
        // ① 일일 구매량을 먼저 기록하고 ② 같은 틱에 출금 후 입장권 아이템을 지급, 출금 실패 시 ③ 기록을 되돌린다.
        // 기록부터 지급·되돌림까지 메뉴는 구매 전 상태를 유지하고 끝나면 바로 다시 읽는다 (D2·D5). END는 모든 끝에서 한 번.
        Runnable finished = () -> plugin.getServer().getPluginManager().callEvent(
                new kr.shkworld.shktown.listener.living.PlayerStatusEvent(id,
                        kr.shkworld.shktown.listener.living.PlayerStatusEvent.Phase.END));
        plugin.getServer().getPluginManager().callEvent(new kr.shkworld.shktown.listener.living.PlayerStatusEvent(id,
                kr.shkworld.shktown.listener.living.PlayerStatusEvent.Phase.BEGIN));
        tasks.run(player, connection -> storage.recordPurchase(connection, id, count, basic, day,
                rules.tickets().basicDaily()), granted -> {
            if (!granted) {
                finished.run();
                player.sendMessage(messages.get("living.slaughter.ticket-daily-limit", "limit", rules.tickets().basicDaily()));
                return;
            }
            Runnable release = () -> tasks.run(id, connection -> {
                storage.releasePurchase(connection, id, count, basic, day);
                return null;
            }, ignored -> finished.run(), () -> {
                finished.run();
                plugin.getLogger().severe("도축 입장권 구매 기록 되돌리기 실패 (오늘 구매 한도가 더 소모됨): player=" + id
                        + ", amount=" + count + ", basic=" + basic);
            });
            // S13: 영수증 결제 + 작업 기록. 보류·기록 실패는 돈이 빠졌을 수 있으므로 일일 구매 기록을 되돌리지 않는다.
            if (!player.isOnline() || !SlaughterTickets.hasRoom(player, count)) {
                player.sendMessage(messages.get("living.slaughter.ticket-no-space"));
                release.run();
                return;
            }
            var request = new kr.shkworld.shktown.service.economy.ItemPurchaseService.Request(id,
                    "ticket:" + (basic ? "basic" : "extra"), "shktown:slaughter_ticket", count,
                    java.math.BigDecimal.valueOf(price), currency);
            purchases.buy(player, request, () -> {
                int overflow = SlaughterTickets.give(player, count);
                if (overflow > 0) {
                    plugin.getLogger().warning("도축 입장권 지급 중 공간 부족 (초과분 드롭): player=" + id + ", dropped=" + overflow);
                }
                player.saveData();
            }, outcome -> {
                switch (outcome) {
                    case CONFIRMED -> {
                        finished.run();
                        player.sendMessage(messages.get("living.slaughter.ticket-bought", "amount", count, "price", price));
                    }
                    case CANCELLED, UNAVAILABLE -> {
                        player.sendMessage(messages.get("living.slaughter.ticket-no-money", "price", price));
                        release.run();
                    }
                    case DUPLICATE -> {
                        player.sendMessage(messages.get("common.busy"));
                        release.run();
                    }
                    case HELD -> {
                        finished.run();
                        player.sendMessage(messages.get("common.purchase-held"));
                    }
                    case RECORD_FAILED -> {
                        finished.run();
                        player.sendMessage(messages.get("common.purchase-record-failed"));
                    }
                }
            });
        }, () -> {
            finished.run();
            unavailable(player);
        });
    }

    /** 입장 화면 상태 값 (메인 스레드). */
    public static final String ENTRY_READY = "ready";

    /**
     * 도축장 입장 화면(입장 전용 NPC)의 동물별 상태 (메인 스레드). 실제 입장({@code /도축장 입장})이 다시 판정하므로 표시 전용이다.
     * 값: {@code ready}, {@code no_license}, {@code in_session}(이미 입장 중), {@code full}(빈 우리 없음),
     * {@code no_tickets}(입장권 부족), {@code no_entries}(오늘 입장 횟수와 도전권을 모두 씀). 모르는 동물이면 null.
     *
     * @param licensed    도축 라이센스 보유 (상태 캐시)
     * @param entriesLeft 오늘 남은 기본 입장 횟수 (상태 캐시)
     * @param legacyPasses 예전 DB 도전권 잔액 (상태 캐시). 가방의 도전권 아이템은 여기서 지금 센다
     */
    public String entryState(Player player, String animalKey, boolean licensed, int entriesLeft, int legacyPasses) {
        var animal = rules.animals().get(animalKey);
        if (animal == null) {
            return null;
        }
        if (!licensed) {
            return "no_license";
        }
        if (byPlayer.containsKey(player.getUniqueId())) {
            return "in_session";
        }
        if (pens.free(animal.key()) <= 0) {
            return "full";
        }
        var decision = SlaughterEntryPlan.decide(animal.tickets(), SlaughterTickets.owned(player), entriesLeft,
                legacyPasses, SlaughterExtraTickets.owned(player));
        return decision.refusal().map(refusal -> switch (refusal) {
            case NO_TICKETS -> "no_tickets";
            case NO_ENTRIES -> "no_entries";
        }).orElse(ENTRY_READY);
    }

    /** 동물별 입장권 수. 모르는 동물이면 -1. */
    public int entryCost(String animalKey) {
        var animal = rules.animals().get(animalKey);
        return animal == null ? -1 : animal.tickets();
    }

    private void enter(Player player, String name) {
        var animal = rules.animals().values().stream()
                .filter(candidate -> candidate.key().equalsIgnoreCase(name) || candidate.name().equals(name)
                        || candidate.name().startsWith(name))
                .findFirst();
        if (animal.isEmpty()) {
            player.sendMessage(messages.get("living.slaughter.usage"));
            return;
        }
        var id = player.getUniqueId();
        if (byPlayer.containsKey(id)) {
            player.sendMessage(messages.get("living.slaughter.already-in-session"));
            return;
        }
        // 우리를 먼저 예약한다 (메인 스레드). 빈 우리가 없으면 입장권을 쓰지 않는다.
        var pen = pens.reserve(animal.get().key(), id);
        if (pen.isEmpty()) {
            player.sendMessage(messages.get("living.slaughter.full", "pen", animal.get().name()));
            return;
        }
        long day = today();
        int cost = animal.get().tickets();
        if (SlaughterTickets.owned(player) < cost) {
            pens.release(pen.get(), id);
            player.sendMessage(messages.get("living.slaughter.no-tickets", "tickets", cost));
            return;
        }
        // entry는 라이센스가 없으면 null (입장 횟수를 건드리지 않았다)
        record Admission(Optional<Integer> grade, Entry entry) {}
        tasks.run(player, connection -> {
            var progress = licenses.findProgress(connection, id, LicenseType.SKINNING);
            if (progress.isEmpty()) {
                return new Admission(Optional.empty(), null);
            }
            return new Admission(Optional.of(progress.get().grade()),
                    storage.enterSlot(connection, id, day, rules.dailyEntries()));
        }, admission -> {
            if (admission.grade().isEmpty()) {
                pens.release(pen.get(), id);
                player.sendMessage(messages.get("living.job.license-required", "job", "도축"));
                return;
            }
            var used = admission.entry();
            // 비동기 단계는 입장 횟수·예전 잔액만 정한다. ITEM(둘 다 없음)이면 가방의 도전권 아이템 1장이 더 필요하고,
            // 그 차감은 동물을 만들기 전에 이 메인 스레드 단계에서 한다 (SLTITEM-REQ-005).
            boolean needsExtra = used == Entry.ITEM;
            if (needsExtra && (!player.isOnline() || SlaughterExtraTickets.owned(player) < 1
                    || SlaughterTickets.owned(player) < cost)) {
                // DB에 쓴 것이 없고 아이템도 아직 건드리지 않았다: 확인과 차감이 같은 틱이라 경합 없이 그대로 거절한다.
                // (입장권을 뺐다가 새로 만들어 돌려주면 옛 입장권의 표식이 사라지고 가방이 차면 발밑에 떨어진다, QA ada2760 D1)
                pens.release(pen.get(), id);
                if (player.isOnline()) {
                    player.sendMessage(SlaughterExtraTickets.owned(player) < 1
                            ? messages.get("living.slaughter.no-entries", "limit", rules.dailyEntries())
                            : messages.get("living.slaughter.no-tickets", "tickets", cost));
                }
                return;
            }
            // 입장 횟수를 쓴 뒤 같은 틱에 입장권·도전권 아이템을 차감한다. 그 사이 사라졌으면 입장을 되돌린다 (복제 방지).
            boolean hasTickets = player.isOnline() && SlaughterTickets.take(player, cost);
            boolean tookExtra = hasTickets && needsExtra && SlaughterExtraTickets.take(player, 1);
            if (hasTickets) {
                // 차감 직후 저장: 입장 처리 중 비정상 종료로 아이템이 되돌아오는 구간을 줄인다 (원자성은 보장하지 않는다).
                player.saveData();
                if (tookExtra) {
                    plugin.getLogger().info("도축 추가 도전권 사용: player=" + id + ", animal=" + animal.get().key());
                }
            }
            boolean extraMissing = needsExtra && !tookExtra;
            if (extraMissing || !hasTickets || !begin(player, animal.get(), pen.get(), admission.grade().get())) {
                pens.release(pen.get(), id);
                if (hasTickets) {
                    giveBack(player, SlaughterTickets.give(player, cost), "도축 입장권", cost);
                }
                if (tookExtra) {
                    giveBack(player, SlaughterExtraTickets.give(player, 1), "도축 추가 도전권", 1);
                }
                if (hasTickets) {
                    player.saveData();
                }
                if (needsExtra) {
                    // 도전권 입장은 DB에 쓴 것이 없다: 되돌릴 기록 없이 안내만 한다 (위에서 확인했으므로 동물 생성 실패 등).
                    if (player.isOnline()) {
                        player.sendMessage(messages.get("living.slaughter.entry-cancelled"));
                    }
                    return;
                }
                tasks.run(id, connection -> {
                    storage.cancelEntry(connection, id, day, 0, used);
                    return null;
                }, ignored -> {
                    if (player.isOnline()) {
                        player.sendMessage(hasTickets ? messages.get("living.slaughter.entry-cancelled")
                                : messages.get("living.slaughter.no-tickets", "tickets", cost));
                    }
                }, () -> plugin.getLogger().severe("도축 입장 취소 기록 실패 (입장권이 차감된 채 남음): player=" + id
                        + ", tickets=" + cost + ", entry=" + used));
            }
        }, () -> {
            pens.release(pen.get(), id);
            unavailable(player);
        });
    }

    /** 돌려준 아이템 중 가방에 못 들어가 발밑에 떨어진 양을 기록한다. */
    private void giveBack(Player player, int overflow, String what, int count) {
        if (overflow > 0) {
            plugin.getLogger().warning(what + " 반환 중 공간 부족 (초과분 드롭): player=" + player.getUniqueId()
                    + ", amount=" + count + ", dropped=" + overflow);
        }
    }

    /** [메인] 텔레포트·동물 생성. 세션을 시작하지 못하면 false (호출자가 입장을 되돌린다). */
    private boolean begin(Player player, SlaughterRules.Animal animal, SlaughterRules.Pen pen, int grade) {
        if (!player.isOnline() || !gate.accepting()) {
            return false;
        }
        var world = plugin.getServer().getWorld(pen.world());
        if (world == null) {
            plugin.getLogger().severe("도축 우리 월드가 없습니다: " + pen.id());
            return false;
        }
        var spawn = location(world, pen.spawn());
        // 이전 세션·크래시로 남은 동물을 치운다 (활성 세션 소유는 건드리지 않음).
        removeOrphans(world.getNearbyEntities(spawn, CLEANUP_RADIUS, CLEANUP_RADIUS, CLEANUP_RADIUS));
        // 세션은 공통 가상 체력의 현재 값에서 시작한다. 즉사 기준(20 이하)은 도축장 예외 규칙(DEC-004·014) 그대로다.
        double entryHealth = health().value(player.getUniqueId());
        var session = new SlaughterSession(player.getUniqueId(), animal, pen, (int) Math.ceil(entryHealth),
                System.currentTimeMillis() + rules.seconds() * 1000L);
        var active = new Active(session, grade, entryHealth);
        // 텔레포트 중 청크 로드(EntitiesLoadEvent)가 새 동물을 고아로 지우지 않도록 생성 전에 세션 ID를 등록한다.
        bySession.put(session.id(), active);
        // MythicMobs API가 돌려준 엔티티만 이 세션의 동물이다. 정해진 수를 모두 만들지 못하면 입장을 되돌린다.
        for (int index = 0; index < rules.animalsPerPen(); index++) {
            Optional<Entity> created;
            try {
                created = MythicSpawner.spawn(animal.mob(), scatter(world, pen));
            } catch (RuntimeException error) {
                plugin.getLogger().log(Level.SEVERE, "도축 동물 생성 오류: " + animal.mob(), error);
                created = Optional.empty();
            }
            if (created.isEmpty()) {
                plugin.getLogger().severe("도축 동물을 생성하지 못해 입장을 되돌립니다 (MythicMobs 몹 " + animal.mob()
                        + " 확인): " + index + "/" + rules.animalsPerPen() + ", pen=" + pen.id());
                discard(active);
                return false;
            }
            mark(created.get(), session);
            nameTag(created.get(), animal);
        }
        try {
            if (!player.teleport(location(world, pen.entry()))) {
                discard(active);
                return false;
            }
        } catch (RuntimeException error) {
            plugin.getLogger().log(Level.SEVERE, "도축 우리 입장 텔레포트 실패: " + pen.id(), error);
            discard(active);
            return false;
        }
        active.expected = rules.animalsPerPen();
        byPlayer.put(player.getUniqueId(), active);
        player.sendMessage(messages.get("living.slaughter.entered", "pen", animal.name(), "count", rules.animalsPerPen(),
                "time", clock(rules.seconds())));
        publishHud(player.getUniqueId(), active);
        showHudPopup(player);
        return true;
    }

    /** 생성한 동물에 종 태그와 세션 ID·소유자를 기록하고 세션에 등록한다 (청크 재로드 후에도 식별 가능). */
    private void mark(Entity entity, SlaughterSession session) {
        entity.addScoreboardTag(session.animal().tag());
        var data = entity.getPersistentDataContainer();
        data.set(sessionKey, PersistentDataType.STRING, session.id().toString());
        data.set(ownerKey, PersistentDataType.STRING, session.player().toString());
        session.spawned(entity.getUniqueId());
    }

    /** [메인] 시작하지 못한 세션: 만든 동물을 지우고 등록을 푼다. 입장 되돌리기·우리 반납은 호출자가 한다. */
    private void discard(Active active) {
        active.session.end(End.SHUTDOWN);
        bySession.remove(active.session.id());
        removeAnimals(active.session);
    }

    private void removeAnimals(SlaughterSession session) {
        for (var animal : session.animals()) {
            var entity = plugin.getServer().getEntity(animal);
            if (entity != null) {
                removeWithName(entity);
            }
        }
    }

    /**
     * 동물 머리 위 이름. 몹 이름표(바닐라)는 글자 크기를 못 바꿔 MythicMobs Display를 비우고, 몹에 태운 TextDisplay로 대신 보여 준다.
     * 이름은 종류별 {@code label}만 쓴다 ("닭"). 식별은 이름이 아니라 태그·PDC 세션 ID로 하므로 표시와 무관하다.
     * VERTICAL 빌보드라 위쪽 이동(translation)이 시선 각도와 상관없이 월드 위쪽으로 적용된다.
     */
    private void nameTag(Entity animal, SlaughterRules.Animal kind) {
        var spec = look.look(kind.key());
        float scale = (float) look.nameScale();
        var name = animal.getWorld().spawn(animal.getLocation(), TextDisplay.class, display -> {
            display.setPersistent(false);
            display.setBillboard(Display.Billboard.VERTICAL);
            display.text(Component.text(spec.label(), NamedTextColor.WHITE));
            display.setDefaultBackground(false);
            display.setBackgroundColor(Color.fromARGB(0, 0, 0, 0));
            display.setShadowed(true);
            display.setTransformation(new Transformation(new Vector3f(0, (float) spec.nameOffset(), 0), new AxisAngle4f(),
                    new Vector3f(scale, scale, scale), new AxisAngle4f()));
        });
        if (!animal.addPassenger(name)) {
            name.remove();
        }
    }

    /** 몹에 태운 이름 표시를 먼저 지운다 (몹만 지우면 이름이 허공에 남는다). */
    private static void removeWithName(Entity animal) {
        for (var passenger : animal.getPassengers()) {
            if (passenger instanceof TextDisplay) {
                passenger.remove();
            }
        }
        animal.remove();
    }

    /** 엔티티 PDC의 세션 ID·소유자가 진행 중 세션과 모두 맞을 때만 그 세션. 위치·태그만으로는 판정하지 않는다. */
    private Optional<Active> activeOf(Entity entity) {
        if (entity == null || entity instanceof Player) {
            return Optional.empty();
        }
        var data = entity.getPersistentDataContainer();
        var sessionId = uuid(data.get(sessionKey, PersistentDataType.STRING));
        var owner = uuid(data.get(ownerKey, PersistentDataType.STRING));
        if (sessionId == null || owner == null) {
            return Optional.empty();
        }
        var active = bySession.get(sessionId);
        if (active == null || !active.session.owns(sessionId, owner, entity.getUniqueId())) {
            return Optional.empty();
        }
        return Optional.of(active);
    }

    private static UUID uuid(String text) {
        if (text == null) {
            return null;
        }
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException error) {
            return null;
        }
    }

    // ---------- 이벤트 (SlaughterListener가 부른다) ----------

    /** 세션 동물이면 그 세션의 주인. 다른 플레이어의 공격 차단에 쓴다. */
    public Optional<UUID> ownerOf(Entity entity) {
        return activeOf(entity).map(active -> active.session.player());
    }

    /** 세션 동물이 아니어도 도축 태그가 있으면 true (세션 밖 도축 몹: 보상 없음). */
    public boolean isSlaughterAnimal(Entity entity) {
        return entity.getScoreboardTags().stream().anyMatch(tags::contains);
    }

    /** 동물 처치: 드롭은 호출자가 비운다. 주인이 잡았을 때만 보상과 경험치를 준다. */
    /** 세션 주인이 자기 동물을 때렸다: 타격 연출 (피해 처리는 바닐라). */
    public void struck(Player attacker, Entity animal) {
        if (ownerOf(animal).filter(owner -> owner.equals(attacker.getUniqueId())).isPresent()) {
            visuals.play(attacker, animal.getLocation().add(0, animal.getHeight() / 2, 0), "hit");
        }
    }

    /**
     * 세션 주인의 공격이 동물을 처치하게 될 때, 보상을 받을 인벤토리 공간이 없으면 그 공격을 취소해야 하는가 (S13 확정 정책:
     * 마지막 공격 취소, 제한시간 유지). 보상은 여기서 미리 굴려 두고 처치 확정 때 같은 값을 지급한다.
     */
    public boolean blockLethalHit(Player attacker, org.bukkit.entity.LivingEntity animal, double damage) {
        var found = activeOf(animal);
        if (found.isEmpty() || !found.get().session.player().equals(attacker.getUniqueId())
                || animal.getHealth() - damage > 0) {
            return false;
        }
        var active = found.get();
        var rewards = active.rolled.computeIfAbsent(animal.getUniqueId(),
                key -> rollRewards(active.session.animal(), active.grade, attacker.getUniqueId()));
        try {
            var items = rewards.entrySet().stream().map(reward -> CustomItems.create(reward.getKey(), reward.getValue()))
                    .toArray(ItemStack[]::new);
            if (CustomItems.canReceive(attacker, items)) {
                return false;
            }
        } catch (IllegalStateException error) {
            return false; // 미등록 보상 아이템은 reward()가 기록한다. 공격을 막지는 않는다.
        }
        attacker.sendActionBar(messages.get("living.slaughter.reward-no-space"));
        return true;
    }

    public void killed(Entity entity, Player killer) {
        var found = activeOf(entity);
        if (found.isEmpty()) {
            return;
        }
        if (killer != null && killer.getUniqueId().equals(found.get().session.player())) {
            visuals.play(killer, entity.getLocation().add(0, entity.getHeight() / 2, 0), "kill");
        }
        entity.getPassengers().stream().filter(TextDisplay.class::isInstance).forEach(Entity::remove);
        var active = found.get();
        var session = active.session;
        if (!session.kill(entity.getUniqueId())) {
            return;
        }
        var owner = plugin.getServer().getPlayer(session.player());
        if (owner != null && killer != null && killer.getUniqueId().equals(session.player())) {
            reward(owner, active, entity.getUniqueId());
        }
        if (active.expected > 0 && session.cleared(active.expected)) {
            complete(active);
        }
    }

    /**
     * 마지막 동물을 잡았다: 곧바로 내보내지 않고 "도축 완료!" 제목과 카운트다운을 보여 준 뒤 퇴장 위치로 이동한다.
     * 마지막 처치 보상(경험치 저장)이 끝나기 전에는 이동하지 않는다 (최대 {@value #REWARD_WAIT_SECONDS}초 더 기다리고 기록).
     * 대기 중에도 세션은 살아 있어 중복 입장·중복 완료는 생기지 않는다. 시간 초과·이탈 판정은 이미 다 잡았으므로 건너뛴다.
     */
    private void complete(Active active) {
        if (active.completing) {
            return;
        }
        active.completing = true;
        var id = active.session.player();
        int delay = look.completeDelaySeconds();
        var player = plugin.getServer().getPlayer(id);
        if (player != null) {
            if (!look.completeSound().isEmpty() && preferences.enabled(id, kr.shkworld.shktown.core.common.Preference.SFX)) {
                player.playSound(player.getLocation(), look.completeSound(), org.bukkit.SoundCategory.MASTER, 1f, 1f);
            }
            player.showTitle(Title.title(messages.get("living.slaughter.complete.title"), Component.empty(),
                    Title.Times.times(Duration.ofMillis(200), Duration.ofSeconds(delay), Duration.ofMillis(500))));
            player.sendActionBar(messages.get("living.slaughter.complete.countdown", "seconds", delay));
        }
        active.countdown = new BukkitRunnable() {
            private int left = delay;
            private int extra;

            @Override
            public void run() {
                if (byPlayer.get(id) != active) {
                    cancel();
                    return;
                }
                left--;
                var online = plugin.getServer().getPlayer(id);
                if (left > 0) {
                    if (online != null) {
                        online.sendActionBar(messages.get("living.slaughter.complete.countdown", "seconds", left));
                    }
                    return;
                }
                if (active.pendingRewards > 0 && ++extra <= REWARD_WAIT_SECONDS) {
                    return;
                }
                if (active.pendingRewards > 0) {
                    plugin.getLogger().warning("도축 보상 저장이 끝나기 전에 퇴장 이동합니다: player=" + id);
                }
                cancel();
                end(active, End.CLEARED);
            }
        }.runTaskTimer(plugin, 20, 20);
    }

    private static final int REWARD_WAIT_SECONDS = 5;

    private void reward(Player owner, Active active, UUID deadAnimal) {
        var animal = active.session.animal();
        var id = owner.getUniqueId();
        // 경험치는 DB(비동기), 아이템은 즉시. 공간은 마지막 공격 전에 검증했고(blockLethalHit), 그래도 부족하면 초과분만 발밑에 떨어진다.
        active.pendingRewards++;
        // 상한(현재 등급 승급 기준, 5급은 experience-cap)은 저장소가 적용한다 (LivingBootstrap에서 등록)
        tasks.run(id, connection -> licenses.grantExperience(connection, id, LicenseType.SKINNING, animal.xp()), granted -> {
            active.pendingRewards--;
            if (granted < 0) {
                plugin.getLogger().warning("도축 경험치 미반영 (라이센스 기록 없음): player=" + id + ", xp=" + animal.xp());
                return;
            }
            if (granted > 0) {
                plugin.getServer().getPluginManager().callEvent(new kr.shkworld.shktown.listener.living.LifeExperienceGainedEvent(
                        id, LicenseType.SKINNING, granted));
            }
        }, () -> {
            active.pendingRewards--;
            plugin.getLogger().severe("도축 경험치 기록 실패: player=" + id + ", xp=" + animal.xp());
        });
        var rolled = active.rolled.remove(deadAnimal);
        var rewards = rolled != null ? rolled : rollRewards(animal, active.grade, owner.getUniqueId());
        var given = new java.util.TreeMap<String, Integer>();
        for (var reward : rewards.entrySet()) {
            try {
                int dropped = CustomItems.give(owner, CustomItems.create(reward.getKey(), reward.getValue()));
                if (dropped > 0) {
                    plugin.getLogger().warning("도축 보상 지급 중 공간 부족 (초과분 드롭): player=" + id + ", item=" + reward.getKey() + ", dropped=" + dropped);
                }
                given.merge(reward.getKey(), reward.getValue(), Integer::sum);
            } catch (IllegalStateException error) {
                plugin.getLogger().log(Level.SEVERE, "도축 보상 아이템 지급 실패: " + reward.getKey(), error);
            }
        }
        // 도감: 처치 1마리가 곧 성공이다 (실패 개념이 없다). 지급한 아이템만 센다
        dex.record(id, kr.shkworld.shktown.persistence.living.DexContent.SKINNING, true, given);
    }

    private DexRecorder dex = DexRecorder.NONE;

    /** 생활 도감 기록 창구 (core/life-dex.md). 지정하지 않으면 기록하지 않는다. */
    public void dex(DexRecorder dex) {
        this.dex = dex == null ? DexRecorder.NONE : dex;
    }

    /** 세션 동물이 세션 플레이어를 공격했다. 바닐라 피해는 호출자가 0으로 한다. 즉사 조건이면 플레이어를 죽인다. */
    public boolean attacked(Player player, Entity damager) {
        var found = activeOf(damager);
        if (found.isEmpty() || !found.get().session.player().equals(player.getUniqueId())) {
            return false;
        }
        var active = found.get();
        boolean fatal = active.session.hit(rules, active.session.animal().attack());
        health().set(player.getUniqueId(), active.session.health()); // 공통 체력 HUD에 바로 반영
        if (fatal) {
            // 실제 Minecraft 사망은 없다 (POL-048, SLAUGHTER-DEC-004). 가상 체력 즉사는 세션 종료와 퇴장 이동이다.
            // 피해는 호출자가 0으로 만든다. setHealth(0)을 부르면 바닐라가 die()를 두 번 부른다.
            defeated(active);
        } else {
            showHealth(player, active);
        }
        return true;
    }

    public boolean inSession(Player player) {
        return byPlayer.containsKey(player.getUniqueId());
    }

    /**
     * 가상 체력 즉사 (POL-048 ⑤: 기절 없이 즉시 사망). 세션 종료, 남은 동물 제거 뒤 서버 공통 사망 처리
     * ({@link #deathHandler}: 사망 페널티, 병원 부활)로 보낸다. 실제 Minecraft 사망은 없다. 입장권·입장 횟수는 돌려주지 않는다.
     */
    private void defeated(Active active) {
        end(active, End.DIED);
    }

    public void quit(Player player) {
        var active = byPlayer.get(player.getUniqueId());
        if (active != null) {
            end(active, End.QUIT);
        }
    }

    /**
     * 세션 없이 우리 안에서 접속하면 출구로 옮긴다 (QA S-3: 크래시로 세션이 사라졌는데 자동 저장된 위치가 우리 안인 경우).
     * 기술 안전장치이며 입장권·입장 횟수 환불은 하지 않는다(환불 정책 없음, 기존과 같다).
     */
    public void joined(Player player) {
        if (byPlayer.containsKey(player.getUniqueId())) {
            return;
        }
        var at = player.getLocation();
        var point = new SlaughterRules.Point(at.getX(), at.getY(), at.getZ(), at.getYaw());
        for (var pen : rules.pens()) {
            if (pen.world().equals(at.getWorld().getName()) && pen.encloses(point)) {
                var exit = location(at.getWorld(), pen.exit());
                if (player.teleport(exit)) {
                    plugin.getLogger().info("[도축] 세션 없이 우리 안에서 접속해 출구로 옮김: player=" + player.getUniqueId()
                            + ", pen=" + pen.id());
                    player.sendMessage(messages.get("living.slaughter.moved-out"));
                }
                return;
            }
        }
    }

    /** 청크와 함께 불러온 도축 몹 중 진행 중 세션의 것이 아닌 것을 지운다 (크래시·종료로 남은 동물). */
    public void removeOrphans(Iterable<? extends Entity> entities) {
        for (var entity : entities) {
            boolean slaughter = isSlaughterAnimal(entity) || entity.getPersistentDataContainer().has(sessionKey);
            if (!(entity instanceof Player) && slaughter && activeOf(entity).isEmpty()) {
                removeWithName(entity);
            }
        }
    }

    // ---------- 타이머·종료 ----------

    private void tick() {
        long now = System.currentTimeMillis();
        for (var active : new ArrayList<>(byPlayer.values())) {
            var player = plugin.getServer().getPlayer(active.session.player());
            if (player == null) {
                end(active, End.QUIT);
                continue;
            }
            if (active.completing) {
                continue; // 다 잡은 뒤 퇴장 대기: 제한시간·이탈 판정과 상태 표시는 하지 않는다 (카운트다운이 안내한다)
            }
            if (active.session.expired(now)) {
                end(active, End.TIMEOUT);
                continue;
            }
            var spawn = active.session.pen().spawn();
            var here = player.getLocation();
            if (!here.getWorld().getName().equals(active.session.pen().world())
                    || here.distanceSquared(new Location(here.getWorld(), spawn.x(), spawn.y(), spawn.z()))
                    > LEAVE_DISTANCE * LEAVE_DISTANCE) {
                end(active, End.LEFT);
                continue;
            }
            showHealth(player, active);
        }
    }

    private void showHealth(Player player, Active active) {
        showHealth(player, active, false);
    }

    private void showHealth(Player player, Active active, boolean looking) {
        showHealth(player, active, looking, false);
    }

    /**
     * 진행 상태 표시. 도축 팝업이 떠 있으면(HUD 켜짐) 체력은 공통 체력 HUD, 남은 시간·처치 수는 도축 팝업이 보여 주므로
     * 액션바에는 시선 안내만 쓴다 (SLAUGHTER-DEC-013: 액션바 중복 표시 제거). 팝업이 없으면(HUD 끔·BetterHud 없음)
     * 액션바가 유일한 표시라 체력·시간·처치 수를 그대로 보여 준다.
     *
     * @param hintEnded 시선 안내가 방금 끝났다 (팝업이 있으면 안내 문구를 지운다)
     */
    private void showHealth(Player player, Active active, boolean looking, boolean hintEnded) {
        publishHud(player.getUniqueId(), active);
        boolean hint = looking && preferences.enabled(player.getUniqueId(), kr.shkworld.shktown.core.common.Preference.HINTS);
        if (hudShown.contains(player.getUniqueId())) {
            if (hint) {
                player.sendActionBar(messages.get("living.slaughter.hint-attack-only"));
            } else if (hintEnded) {
                player.sendActionBar(net.kyori.adventure.text.Component.empty());
            }
            return;
        }
        var status = messages.get("living.slaughter.status", "health", active.session.health(),
                "max", health().max(), "time", clock(Math.max(0, active.session.remainingSeconds(System.currentTimeMillis()))),
                "killed", active.session.killed(), "count", active.expected);
        player.sendActionBar(hint ? status.append(messages.get("living.slaughter.hint-attack")) : status);
    }

    private kr.shkworld.shktown.service.health.VirtualHealth health() {
        if (health == null) {
            health = new kr.shkworld.shktown.service.health.VirtualHealth(
                    kr.shkworld.shktown.service.health.VirtualHealth.DEFAULT_MAX);
        }
        return health;
    }

    /** 초 → "분:초" (채팅·액션바·HUD가 같은 표기를 쓴다). */
    static String clock(long seconds) {
        return (seconds / 60) + ":" + String.format("%02d", seconds % 60);
    }

    /** 세션 상태를 HUD 값으로 내보낸다 (메인 스레드). 숫자는 구분 기호 없는 정수 문자열이다 (UI-07 형식 규칙). */
    private void publishHud(UUID id, Active active) {
        var session = active.session;
        long left = Math.max(0, session.remainingSeconds(System.currentTimeMillis()));
        hudValues.put(id, Map.of(
                "slaughter_title", session.animal().name(),
                "slaughter_count", session.killed() + "/" + active.expected,
                "slaughter_killed", String.valueOf(session.killed()),
                "slaughter_total", String.valueOf(active.expected),
                "slaughter_time", clock(left),
                "slaughter_time_left", String.valueOf(left),
                "slaughter_time_total", String.valueOf(rules.seconds()))); // 체력은 공통 가상 체력 (DEC-013)
    }

    /** BetterHud가 있고 HUD 설정이 켜져 있으면 도축 팝업을 띄운다. */
    private void showHudPopup(Player player) {
        var server = plugin.getServer();
        if (!server.getPluginManager().isPluginEnabled("BetterHud")
                || !preferences.enabled(player.getUniqueId(), kr.shkworld.shktown.core.common.Preference.HUD)) {
            return;
        }
        try {
            if (server.dispatchCommand(server.getConsoleSender(), "hud popup show " + player.getName() + " " + HUD_POPUP)) {
                hudShown.add(player.getUniqueId());
            }
        } catch (RuntimeException error) {
            plugin.getLogger().log(Level.WARNING, "도축 HUD 팝업을 띄우지 못했습니다 (액션바로 표시): " + player.getName(), error);
        }
    }

    /** HUD 설정을 끄면 도축 팝업을 걷는다. 이후 진행 상태는 액션바로 돌아간다. */
    public void hideHud(Player player) {
        hideHudPopup(player.getUniqueId());
    }

    /** 도축 중에 HUD 설정을 다시 켜면 팝업을 다시 띄운다 (QA 지적 2026-12-16). 값은 이미 게시되어 있다. */
    public void showHud(Player player) {
        if (byPlayer.containsKey(player.getUniqueId()) && !hudShown.contains(player.getUniqueId())) {
            showHudPopup(player);
        }
    }

    private void hideHudPopup(UUID id) {
        if (!hudShown.remove(id)) {
            return;
        }
        var server = plugin.getServer();
        var player = server.getPlayer(id);
        if (player != null && server.getPluginManager().isPluginEnabled("BetterHud")) {
            try {
                server.dispatchCommand(server.getConsoleSender(), "hud popup hide " + player.getName() + " " + HUD_POPUP);
            } catch (RuntimeException error) {
                plugin.getLogger().log(Level.WARNING, "도축 HUD 팝업을 닫지 못했습니다: " + player.getName(), error);
            }
        }
    }

    /** 시선 안내: 내 세션의 공격 가능한 동물을 바라보면 액션바로 행동을 안내하고, 시선이 벗어나면 안내를 지운다. 동물 위 힌트 이미지는 없다. */
    private void hintTick() {
        for (var active : byPlayer.values()) {
            var player = plugin.getServer().getPlayer(active.session.player());
            if (player == null || active.completing) {
                continue;
            }
            var target = player.getTargetEntity(6);
            boolean looking = target != null && isSlaughterAnimal(target) && ownerOf(target)
                    .filter(owner -> owner.equals(player.getUniqueId())).isPresent();
            if (looking) {
                active.hinting = true;
                showHealth(player, active, true);
            } else if (active.hinting) {
                active.hinting = false;
                showHealth(player, active, false, true);
            }
        }
    }

    /** 남은 동물 제거, 우리 반납, 퇴장 위치로 이동. 환불은 없다 (기획 §3.라.e). */
    private void end(Active active, End reason) {
        var session = active.session;
        if (!session.end(reason)) {
            return;
        }
        if (active.countdown != null) {
            active.countdown.cancel();
        }
        byPlayer.remove(session.player());
        bySession.remove(session.id());
        hudValues.remove(session.player());
        hideHudPopup(session.player());
        removeAnimals(session);
        pens.release(session.pen(), session.player());
        var world = plugin.getServer().getWorld(session.pen().world());
        var player = plugin.getServer().getPlayer(session.player());
        boolean commonDeath = reason == End.DIED && player != null && deathHandler != null;
        if (commonDeath) {
            // 서버 공통 사망: 페널티·병원 이동·부활 체력은 공통 체력이 정한다 (「라이센스/도축업」 사망 처리)
            deathHandler.accept(player);
        } else {
            // [임시] 즉사가 아닌 종료는 도축에서 잃은 가상 체력을 입장 때 값으로 되돌린다 (세션 체력은 도축 전용, POL-048·DEC-014)
            health().set(session.player(), active.entryHealth);
        }
        if (world != null && !commonDeath) {
            var exit = location(world, session.pen().exit());
            if (player != null) {
                player.teleport(exit);
            }
        }
        if (player != null && reason != End.QUIT) {
            String key = switch (reason) {
                case CLEARED -> "living.slaughter.end.cleared";
                case TIMEOUT -> "living.slaughter.end.timeout";
                case LEFT -> "living.slaughter.end.left";
                case DIED -> "living.slaughter.end.died";
                case SHUTDOWN, QUIT -> "living.slaughter.end.shutdown";
            };
            player.sendMessage(messages.get(key, "killed", session.killed(), "count", active.expected));
        }
    }

    /** 서버 종료: 모든 세션을 끝내고 플레이어를 퇴장 위치로 보낸다. */
    public void close() {
        for (var active : new ArrayList<>(byPlayer.values())) {
            // 이미 다 잡아 퇴장 대기 중이면 정상 완료로 끝낸다 (종료 문구 대신)
            end(active, active.completing ? End.CLEARED : End.SHUTDOWN);
        }
    }

    // ---------- 관리 ----------

    /**
     * /도축장관리 도전권지급 <플레이어> <수량> (추가 도전권 아이템을 가방에 직접 지급한다, SLTITEM-REQ-007·009.
     * 접속 중인 플레이어만 받고, 가방 공간이 모자라면 지급하지 않고 알린다. 지급·거절 모두 로그를 남긴다),
     * /도축장관리 입장초기화 <플레이어> (오늘 입장 사용 횟수만 0으로. 검수·운영 보정용, 개발자 2026-12-09).
     */
    public void admin(CommandSender sender, String[] args) {
        if (!sender.hasPermission("shktown.slaughter.admin")) {
            sender.sendMessage(messages.get("common.no-permission"));
            return;
        }
        if (!gate.accepting()) {
            sender.sendMessage(gate.refusal());
            return;
        }
        boolean reset = args.length == 2 && args[0].equals("입장초기화");
        if (!reset && (args.length != 3 || !args[0].equals("도전권지급"))) {
            sender.sendMessage(messages.get("living.slaughter.admin-usage"));
            return;
        }
        var target = plugin.getServer().getOfflinePlayerIfCached(args[1]);
        if (target == null) {
            sender.sendMessage(messages.get("living.slaughter.admin-unknown-player", "player", args[1]));
            return;
        }
        if (reset) {
            resetEntries(sender, target);
            return;
        }
        int amount;
        try {
            amount = Integer.parseInt(args[2]);
        } catch (NumberFormatException error) {
            amount = 0;
        }
        if (amount < 1 || amount > MAX_GRANT) {
            sender.sendMessage(messages.get("living.slaughter.ticket-amount", "max", MAX_GRANT));
            return;
        }
        var id = target.getUniqueId();
        var online = target.getPlayer();
        if (online == null) {
            sender.sendMessage(messages.get("living.slaughter.admin-offline", "player", args[1]));
            return;
        }
        if (!SlaughterExtraTickets.hasRoom(online, amount)) {
            plugin.getLogger().warning("도축 추가 도전권 지급 거절(공간 부족): by=" + sender.getName() + ", player=" + id
                    + ", amount=" + amount);
            sender.sendMessage(messages.get("living.slaughter.admin-no-space", "player", args[1], "amount", amount));
            return;
        }
        int dropped = SlaughterExtraTickets.give(online, amount);
        online.saveData();
        plugin.getLogger().info("도축 추가 도전권 지급: by=" + sender.getName() + ", player=" + id + ", amount=" + amount
                + (dropped > 0 ? ", dropped=" + dropped : ""));
        sender.sendMessage(messages.get("living.slaughter.admin-granted", "player", args[1], "amount", amount,
                "have", SlaughterExtraTickets.owned(online)));
        online.sendMessage(messages.get("living.slaughter.passes-received", "amount", amount));
    }

    private void resetEntries(CommandSender sender, org.bukkit.OfflinePlayer target) {
        var id = target.getUniqueId();
        String name = target.getName() != null ? target.getName() : id.toString();
        long day = today();
        tasks.run(id, connection -> storage.resetEntries(connection, id, day), before -> {
            plugin.getLogger().info("도축 입장 횟수 초기화: by=" + sender.getName() + ", player=" + name + "(" + id
                    + "), at=" + java.time.Instant.now() + ", day=" + LocalDate.ofEpochDay(day) + ", used=" + before + "->0");
            sender.sendMessage(messages.get("living.slaughter.admin-entries-reset", "player", name, "before", before));
        }, () -> sender.sendMessage(messages.get("living.slaughter.unavailable")));
    }

    private long today() {
        return LocalDate.now(rules.zone()).toEpochDay();
    }

    /** 우리 안의 무작위 생성 지점. 발·머리 칸이 비어 있는 곳만 쓰고, 못 찾으면 생성 중심을 쓴다 (한 점에 겹쳐도 입장은 된다). */
    private static Location scatter(org.bukkit.World world, SlaughterRules.Pen pen) {
        var random = ThreadLocalRandom.current();
        for (int attempt = 0; attempt < 8; attempt++) {
            var candidate = location(world, pen.scatter(random));
            if (candidate.getBlock().isPassable() && candidate.clone().add(0, 1, 0).getBlock().isPassable()) {
                return candidate;
            }
        }
        return location(world, pen.spawn());
    }

    private static Location location(org.bukkit.World world, SlaughterRules.Point point) {
        return new Location(world, point.x(), point.y(), point.z(), point.yaw(), 0);
    }

    private Economy economy() {
        var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
        if (registration == null) {
            throw new IllegalStateException("Vault 경제 시스템에 연결되어 있지 않습니다.");
        }
        return registration.getProvider();
    }

    private void unavailable(CommandSender sender) {
        sender.sendMessage(messages.get("living.slaughter.unavailable"));
    }

    /** 테스트·진단용: 진행 중 세션 수. */
    public int sessions() {
        return byPlayer.size();
    }
}
