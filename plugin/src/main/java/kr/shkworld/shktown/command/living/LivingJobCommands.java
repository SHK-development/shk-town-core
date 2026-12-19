package kr.shkworld.shktown.command.living;

import kr.shkworld.shktown.config.time.TimeSettings;
import kr.shkworld.shktown.config.living.LivingJobOffers;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.persistence.living.LivingDeliveryStorage;

import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.license.PromotionInventory;
import kr.shkworld.shktown.service.license.PromotionService;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.economy.ItemPurchaseService;
import kr.shkworld.shktown.service.economy.ItemPurchases;
import kr.shkworld.shktown.task.PlayerTasks;
import net.kyori.adventure.text.Component;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 채광·벌목 공통 명령: 현황·기본 도구 구매, 승급, 교환, 일일 납품 (RESOURCE-NODE-DEC-004 A안). 직업 차이는
 * {@link Profile}(라이선스·이름·문구)과 {@link LivingJobOffers}(설정)로만 둔다. 설정에 없는 기능은 꺼져 있다.
 */
public final class LivingJobCommands {
    /**
     * @param name         명령 이름의 기준 ({@code name}, {@code name+"승급"}, {@code name+"교환"}, {@code name+"납품"})
     * @param material     재료를 부르는 말 (안내 문구)
     * @param tool         기본 도구 이름 (안내 문구)
     * @param toolPurchase 기본 도구 구매 하위 명령
     * @param trades       교환·일일 납품 명령이 있는가 (농사는 기획에 없다: 농사 기획서 §1.다)
     * @param howToGet     라이센스가 없을 때 안내 문구 키 (튜토리얼 지급 3종과 NPC 취득 종목이 다르다, POLICIES-POL-022)
     */
    public record Profile(LicenseType license, String name, String material, String tool, String toolPurchase,
                   boolean trades, String howToGet) {
        static final String TUTORIAL = "living.job.how-to-get.tutorial";
        public static final Profile WOODCUTTING = new Profile(LicenseType.WOODCUTTING, "벌목", "원목", "도끼", "도끼구매", true, TUTORIAL);
        public static final Profile MINING = new Profile(LicenseType.MINING, "채광", "광석", "곡괭이", "곡괭이구매", true, TUTORIAL);
        public static final Profile FISHING = new Profile(LicenseType.FISHING, "낚시", "물고기", "낚싯대", "낚싯대구매", true, TUTORIAL);
        public static final Profile FARMING = new Profile(LicenseType.FARMING, "농사", "농작물", "낫", "낫구매", false,
                "living.job.how-to-get.license");
        /** 도축 (slaughter.md): 라이센스는 NPC에서 구매 (/도축 라이센스구매). ID는 기존 skinning (SLAUGHTER-DEC-001). */
        public static final Profile SLAUGHTER = new Profile(LicenseType.SKINNING, "도축", "고기", "칼", "칼구매", false,
                "living.job.how-to-get.purchase");
        static final String LICENSE_PURCHASE = "라이센스구매";

        public List<String> commands() {
            return trades ? List.of(name, name + "승급", name + "교환", name + "납품") : List.of(name, name + "승급");
        }
    }

    private final JavaPlugin plugin;
    private final Profile profile;
    private final LivingDeliveryStorage storage;
    /** MeowEco가 없으면 null: 승급만 막고 다른 기능은 그대로 쓴다. */
    private final PromotionService promotions;
    private final ItemPurchases purchases;
    private final String currency;
    private final PlayerTasks tasks;
    private final LivingJobOffers offers;
    /** 기존 납품 기록 복사·확인에 실패하면 false: 하루 1회 보장을 확인할 수 없어 납품만 막는다. */
    private final boolean deliveries;
    private final ServiceGate gate;
    private final Messages messages;

    public LivingJobCommands(JavaPlugin plugin, Profile profile, LivingDeliveryStorage storage, PromotionService promotions,
                ItemPurchases purchases, String currency, PlayerTasks tasks, LivingJobOffers offers, boolean deliveries, ServiceGate gate,
                Messages messages) {
        this.plugin = plugin;
        this.profile = profile;
        this.storage = storage;
        this.promotions = promotions;
        this.purchases = purchases;
        this.currency = currency;
        this.tasks = tasks;
        this.offers = offers;
        this.deliveries = deliveries;
        this.gate = gate;
        this.messages = messages;
    }

    public void enable() {
        var names = profile.commands();
        // 하나라도 없으면 아무것도 연결하지 않는다 (일부 명령만 켜진 직업 방지).
        for (var name : names) {
            Objects.requireNonNull(plugin.getCommand(name), "plugin.yml에 없는 명령: " + name);
        }
        bind(names.get(0), this::overview);
        bind(names.get(1), this::promote);
        if (profile.trades()) {
            bind(names.get(2), this::exchange);
            bind(names.get(3), this::delivery);
        }
        var off = new java.util.ArrayList<String>();
        offers.tool().ifPresentOrElse(tool -> {}, () -> off.add("기본 도구 구매"));
        if (offers.promotions().isEmpty()) {
            off.add("승급");
        }
        if (profile.trades() && offers.exchanges().isEmpty()) {
            off.add("교환");
        }
        if (profile.trades() && offers.delivery().isEmpty()) {
            off.add("일일 납품");
        }
        if (deliveries && offers.delivery().filter(d -> d.places().isEmpty()).isPresent()) {
            // 일일 납품은 현장에서만 한다 (POL-093 ③). 장소가 없으면 납품을 받지 않으므로 운영진이 알아야 한다.
            plugin.getLogger().warning(profile.name() + " 납품 장소(delivery.places)가 없어 일일 납품을 받지 않습니다 (서버의 "
                    + profile.license().getId() + ".yml에 장소를 넣으세요)");
        }
        if (!off.isEmpty()) {
            // 기획에 없어 일부러 비운 기능(예: 낚시 교환)도 있으므로 경고가 아니라 안내로 남긴다 (25565 배포 문의, 12-16)
            plugin.getLogger().info(profile.name() + " 설정에 없어 쓰지 않는 기능: " + String.join(", ", off)
                    + " (서버의 " + profile.license().getId() + ".yml 확인)");
        }
    }

    @FunctionalInterface
    private interface Handler {
        boolean handle(Player player, String[] args);
    }

    private void bind(String name, Handler handler) {
        Objects.requireNonNull(plugin.getCommand(name), "plugin.yml에 없는 명령: " + name)
                .setExecutor((sender, command, label, args) -> {
                    if (!(sender instanceof Player player)) {
                        sender.sendMessage(messages.get("common.player-only"));
                        return true;
                    }
                    if (!gate.accepting()) {
                        sender.sendMessage(gate.refusal());
                        return true;
                    }
                    if (tasks.busy(player.getUniqueId())) {
                        sender.sendMessage(messages.get("common.busy"));
                        return true;
                    }
                    try {
                        return handler.handle(player, args);
                    } catch (IllegalStateException error) {
                        sender.sendMessage(error.getMessage());
                        return true;
                    }
                });
    }

    private boolean overview(Player player, String[] args) {
        if (args.length == 1 && args[0].equals(Profile.LICENSE_PURCHASE) && offers.purchase().isPresent()) {
            purchaseLicense(player);
            return true;
        }
        // 도축 칼은 라이센스 없이 돈만 있으면 산다 (도축업 기획 §3.바: 라이센스는 입장권·입장에만 필요).
        if (args.length == 1 && args[0].equals(profile.toolPurchase()) && profile.license() == LicenseType.SKINNING) {
            buyTool(player);
            return true;
        }
        if (args.length > 1 || (args.length == 1 && !args[0].equals(profile.toolPurchase()))) {
            return false;
        }
        var old = storage.legacyFor(profile.license(), player.getUniqueId());
        tasks.run(player, connection -> storage.progress(connection, player.getUniqueId(), profile.license(), old), result -> {
            if (!player.isOnline()) {
                return;
            }
            if (result.isEmpty()) {
                player.sendMessage(messages.get(profile.howToGet(), "job", profile.name()));
            } else if (args.length == 1) {
                buyTool(player);
            } else {
                var progress = result.get();
                player.sendMessage(messages.get("living.job.status", "job", profile.name(), "grade", progress.grade(),
                        "xp", progress.experience()));
            }
        }, () -> unavailable(player));
        return true;
    }

    private void buyTool(Player player) {
        var offer = offers.tool();
        if (offer.isEmpty()) {
            notReady(player);
            return;
        }
        try {
            var tool = CustomItems.create(offer.get().item(), 1);
            if (!CustomItems.canReceive(player, tool)) {
                player.sendMessage(messages.get("living.job.tool-no-space"));
                return;
            }
            // POL-087 (D-021 A): 영수증 결제를 쓸 수 없으면 기록 없는 직접 출금으로 팔지 않는다.
            if (!ItemPurchases.usable(purchases)) {
                player.sendMessage(messages.get("common.purchase-unavailable"));
                return;
            }
            // S13: 영수증 결제 + 작업 기록. 출금이 지급보다 먼저이고 중복 요청은 막힌다.
            var request = new ItemPurchaseService.Request(player.getUniqueId(), "tool:" + offer.get().item(),
                    offer.get().item(), 1, BigDecimal.valueOf(offer.get().price()), currency);
            purchases.buy(player, request, () -> {
                CustomItems.give(player, tool);
                player.saveData();
            }, outcome -> {
                if (!player.isOnline()) {
                    return;
                }
                switch (outcome) {
                    case CONFIRMED -> player.sendMessage(messages.get("living.job.tool-purchased", "job",
                            profile.name(), "tool", profile.tool()));
                    case CANCELLED, UNAVAILABLE -> player.sendMessage(messages.get("living.job.tool-purchase-failed",
                            "tool", profile.tool()));
                    case DUPLICATE -> player.sendMessage(messages.get("common.busy"));
                    case HELD -> player.sendMessage(messages.get("common.purchase-held"));
                    case RECORD_FAILED -> player.sendMessage(messages.get("common.purchase-record-failed"));
                }
            });
        } catch (IllegalStateException error) {
            player.sendMessage(error.getMessage());
        }
    }

    private boolean exchange(Player player, String[] args) {
        if (offers.exchanges().isEmpty()) {
            notReady(player);
            return true;
        }
        var rule = args.length == 1 ? offers.exchanges().get(args[0]) : null;
        if (rule == null) {
            usage(player, profile.name() + "교환", offers.exchanges());
            return true;
        }
        trade(player, rule, messages.get("living.job.exchanged", "job", profile.name()), kr.shkworld.shktown.core.bank.LedgerKind.EXCHANGE);
        return true;
    }

    /** 납품 장소 안인가. 아니면 안내한다 (POL-093 ③, RESOURCE-NODE-REQ-015·017). 메인 스레드. */
    private boolean atDeliveryPlace(Player player, LivingJobOffers.Delivery delivery) {
        if (delivery.places().isEmpty()) {
            player.sendMessage(messages.get("living.job.delivery-no-place", "job", profile.name()));
            return false;
        }
        var at = player.getLocation();
        if (delivery.atPlace(at.getWorld().getName(), at.getBlockX(), at.getBlockY(), at.getBlockZ())) {
            return true;
        }
        player.sendMessage(messages.get("living.job.delivery-wrong-place", "job", profile.name(), "places",
                delivery.placeNames()));
        return false;
    }

    private boolean delivery(Player player, String[] args) {
        var delivery = offers.delivery();
        if (delivery.isEmpty() || !deliveries) {
            notReady(player);
            return true;
        }
        var quests = delivery.get().quests();
        String tier = args.length == 1 ? args[0].toLowerCase(Locale.ROOT) : "";
        var rule = quests.get(tier);
        if (rule == null) {
            usage(player, profile.name() + "납품", quests);
            return true;
        }
        if (!atDeliveryPlace(player, delivery.get())) {
            return true;
        }
        var id = player.getUniqueId();
        var old = storage.legacyFor(profile.license(), id);
        var zone = delivery.get().zone();
        long day = deliveryPeriod(zone);
        // 오늘 이미 완료했으면 재료 확인보다 먼저 "완료"를 안내한다.
        tasks.run(player, connection -> storage.doneToday(connection, id, profile.license(), tier, day), done -> {
            if (!atDeliveryPlace(player, delivery.get())) {
                // DB 확인 사이에 장소를 벗어났다: 납품권을 예약하지 않는다
                return;
            }
            if (done) {
                player.sendMessage(messages.get("living.job.delivery-already-done", "job", profile.name(),
                        "reset", TimeSettings.dailyQuest().resetText(java.time.Instant.now(), zone)));
            } else if (!CustomItems.has(player, rule.materials())) {
                player.sendMessage(messages.get("living.job.delivery-materials-missing", "material", profile.material()));
            } else {
                reserveAndTrade(player, rule, tier, id, old, zone, day);
            }
        }, () -> unavailable(player));
        return true;
    }

    /** 이번 일일 납품 기간 번호 (time.yml reset.daily-quest). 납품 기록은 이 번호로 저장·비교한다. */
    private static long deliveryPeriod(java.time.ZoneId zone) {
        return TimeSettings.dailyQuestPeriod(java.time.Instant.now(), zone);
    }

    private void reserveAndTrade(Player player, LivingJobOffers.Trade rule, String tier, UUID id,
                LivingDeliveryStorage.Legacy old, java.time.ZoneId zone, long day) {
        if (rule.box() != null) {
            // 보상 상자 아이템이 없으면 납품권을 예약하기 전에 거절한다 (예약 후 해제 실패로 납품권만 잃는 경우 방지).
            // 비동기 콜백 안이라 예외가 던져지면 스케줄러 오류로만 남고 플레이어는 응답을 못 받으므로 여기서 잡아 안내한다.
            try {
                CustomItems.create(rule.box(), 1);
            } catch (IllegalStateException error) {
                player.sendMessage(error.getMessage());
                return;
            }
        }
        // 예약(DB)부터 지급·되돌림까지 메뉴는 납품 전 상태를 유지하고, 끝나면 바로 다시 읽는다 (D2)
        status(id, kr.shkworld.shktown.listener.living.PlayerStatusEvent.Phase.BEGIN);
        tasks.run(player, connection -> {
            storage.progress(connection, id, profile.license(), old);
            return storage.reserveDay(connection, id, profile.license(), tier, day);
        }, reserved -> {
            if (!reserved) {
                status(id, kr.shkworld.shktown.listener.living.PlayerStatusEvent.Phase.END);
                player.sendMessage(messages.get("living.job.delivery-already-done", "job", profile.name(),
                        "reset", TimeSettings.dailyQuest().resetText(java.time.Instant.now(), zone)));
                return;
            }
            try {
                if (player.isOnline() && deliveryPeriod(zone) == day
                        && trade(player, rule, messages.get("living.job.delivery-done", "job", profile.name()),
                        kr.shkworld.shktown.core.bank.LedgerKind.DELIVERY)) {
                    status(id, kr.shkworld.shktown.listener.living.PlayerStatusEvent.Phase.END);
                    return;
                }
            } catch (IllegalStateException error) {
                player.sendMessage(error.getMessage());
            }
            tasks.run(player, connection -> {
                storage.releaseDay(connection, id, profile.license(), tier, day);
                return null;
            }, ignored -> status(id, kr.shkworld.shktown.listener.living.PlayerStatusEvent.Phase.END), () -> {
                status(id, kr.shkworld.shktown.listener.living.PlayerStatusEvent.Phase.END);
                unavailable(player);
            });
        }, () -> {
            status(id, kr.shkworld.shktown.listener.living.PlayerStatusEvent.Phase.END);
            unavailable(player);
        });
    }

    /** 메뉴 상태 캐시에 거래 시작·끝을 알린다 (메인 스레드). */
    private void status(UUID id, kr.shkworld.shktown.listener.living.PlayerStatusEvent.Phase phase) {
        plugin.getServer().getPluginManager().callEvent(new kr.shkworld.shktown.listener.living.PlayerStatusEvent(id, phase));
    }

    private boolean trade(Player player, LivingJobOffers.Trade rule, Component message,
                          kr.shkworld.shktown.core.bank.LedgerKind kind) {
        var materials = rule.materials();
        if (!CustomItems.has(player, materials)) {
            player.sendMessage(messages.get("living.job.materials-missing"));
            return false;
        }
        ItemStack box = rule.box() == null ? null : CustomItems.create(rule.box(), 1);
        if (box != null && !CustomItems.canReceive(player, box)) {
            player.sendMessage(messages.get("living.job.box-no-space"));
            return false;
        }
        int money = rule.money();
        // 아이템 증발 금지 (개발자 결정 D-005 F, 이전 S13 "재료 먼저 차감·유실을 택함"을 대체): 확인·공간 확인 → 입금 → 재료 회수
        // → 저장을 이 메인 스레드 호출 하나에서 한다. 입금 커밋과 가방 저장 사이에 서버가 죽으면 돈과 재료가 함께 남을 수 있지만
        // (복제, ms 창) 재료만 사라지지는 않는다. 입금이 실패하면 아무것도 회수하지 않는다.
        var ledger = kr.shkworld.shktown.service.bank.LedgerHook.of(plugin);
        var id = player.getUniqueId();
        if (money > 0 && !ledger.move(id, kind, money, profile.name(), null,
                () -> economy().depositPlayer(player, money).transactionSuccess())) {
            player.sendMessage(messages.get("living.job.reward-failed"));
            return false;
        }
        if (!CustomItems.has(player, materials)) {
            // 같은 틱이라 일어나지 않아야 한다. 일어나면 입금을 되돌린다
            if (money > 0 && !ledger.move(id, kind, -money, profile.name(), "취소",
                    () -> economy().withdrawPlayer(player, money).transactionSuccess())) {
                plugin.getLogger().severe("[" + profile.name() + "] 재료 회수 실패 뒤 입금 되돌리기 실패(수동 확인 필요): player="
                        + player.getUniqueId() + ", amount=" + money);
            }
            player.sendMessage(messages.get("living.job.materials-missing"));
            return false;
        }
        CustomItems.take(player, new HashMap<>(materials));
        if (box != null) {
            CustomItems.give(player, box);
        }
        player.saveData();
        player.sendMessage(message);
        return true;
    }

    /**
     * NPC 라이센스 구매 (도축 기획 §3.가): 미보유·선행 라이센스 등급을 비동기로 확인하고, 재료를 메인 스레드에서 확인한 뒤
     * 승급과 같은 영수증 결제·작업 기록 흐름(tx_type LICENSE_PURCHASE)으로 9급을 발급한다. 최종 미보유 판정은 기록 단계의
     * 같은 DB 트랜잭션에서 다시 한다 (그 사이 다른 경로로 받았으면 보류).
     */
    private void purchaseLicense(Player player) {
        var rule = offers.purchase().orElseThrow();
        if (promotions == null || !promotions.paymentsAvailable()) {
            paymentsUnavailable(player);
            return;
        }
        var id = player.getUniqueId();
        // 이전 벌목 기록 읽기는 파일 I/O이므로 기존 명령과 같이 메인 스레드에서 미리 한다.
        var legacy = new java.util.EnumMap<LicenseType, LivingDeliveryStorage.Legacy>(LicenseType.class);
        rule.requires().keySet().forEach(type -> legacy.put(type, storage.legacyFor(type, id)));
        record Check(boolean owned, boolean prerequisites) {}
        tasks.run(player, connection -> {
            boolean owned = licenses().findProgress(connection, id, profile.license()).isPresent();
            boolean prerequisites = true;
            for (var required : rule.requires().entrySet()) {
                var progress = storage.progress(connection, id, required.getKey(), legacy.get(required.getKey()));
                prerequisites &= progress.isPresent() && progress.get().grade() <= required.getValue();
            }
            return new Check(owned, prerequisites);
        }, check -> {
            if (!player.isOnline()) {
                return;
            }
            if (check.owned()) {
                player.sendMessage(messages.get("living.job.license-owned", "job", profile.name()));
                return;
            }
            var materials = new HashMap<>(rule.materials());
            if (!check.prerequisites() || !CustomItems.has(player, materials)) {
                var missing = new java.util.ArrayList<String>();
                if (!check.prerequisites()) {
                    var names = new java.util.ArrayList<String>();
                    rule.requires().forEach((type, grade) -> names.add(koreanName(type) + " " + grade + "급"));
                    missing.add("선행 라이센스 " + String.join("·", names) + " 이상");
                }
                var items = CustomItems.shortages(player, materials);
                if (!items.isEmpty()) {
                    missing.add(items);
                }
                player.sendMessage(messages.get("living.job.license-purchase-requirements", "job", profile.name(),
                        "missing", String.join(", ", missing), "price", String.format("%,d", rule.price())));
                return;
            }
            if (!promotions.paymentsAvailable()) {
                paymentsUnavailable(player);
                return;
            }
            if (!gate.accepting()) {
                player.sendMessage(gate.refusal());
                return;
            }
            var request = new PromotionService.Request(id, profile.license(), 9, 0,
                    BigDecimal.valueOf(rule.price()), currency, materials, PromotionService.Kind.PURCHASE);
            tasks.run(player, connection -> promotions.start(connection, request), start -> settle(id, start),
                    () -> unavailable(player));
        }, () -> unavailable(player));
    }

    private static String koreanName(LicenseType type) {
        return switch (type) {
            case WOODCUTTING -> "벌목";
            case MINING -> "채광";
            case FISHING -> "낚시";
            case FARMING -> "농사";
            case SKINNING -> "도축";
            default -> type.getId();
        };
    }

    private kr.shkworld.shktown.persistence.license.LifeLicenseRepository licenses() {
        return storage.licenses();
    }

    private boolean promote(Player player, String[] args) {
        if (args.length != 0) {
            return false;
        }
        if (offers.promotions().isEmpty()) {
            notReady(player);
            return true;
        }
        if (promotions == null || !promotions.paymentsAvailable()) {
            paymentsUnavailable(player);
            return true;
        }
        var id = player.getUniqueId();
        var old = storage.legacyFor(profile.license(), id);
        tasks.run(player, connection -> storage.progress(connection, id, profile.license(), old), result -> {
            if (!player.isOnline()) {
                return;
            }
            if (result.isEmpty()) {
                player.sendMessage(messages.get("living.job.license-required", "job", profile.name()));
                return;
            }
            int grade = result.get().grade();
            var rule = offers.promotions().get(grade);
            if (rule == null) {
                player.sendMessage(messages.get("living.job.max-grade"));
                return;
            }
            try {
                var costs = new HashMap<>(rule.materials());
                if (result.get().experience() < rule.xp() || !CustomItems.has(player, costs)) {
                    var missing = new java.util.ArrayList<String>();
                    if (result.get().experience() < rule.xp()) {
                        missing.add("경험치 " + result.get().experience() + "/" + rule.xp());
                    }
                    var items = CustomItems.shortages(player, costs);
                    if (!items.isEmpty()) {
                        missing.add(items);
                    }
                    player.sendMessage(messages.get("living.job.promotion-requirements", "material", profile.material(),
                            "missing", String.join(", ", missing)));
                    return;
                }
                if (!promotions.paymentsAvailable()) {
                    paymentsUnavailable(player);
                    return;
                }
                // 진행 조회 사이에 종료 준비가 시작됐으면 출금을 시작하지 않는다.
                if (!gate.accepting()) {
                    player.sendMessage(gate.refusal());
                    return;
                }
                var request = new PromotionService.Request(id, profile.license(), grade, rule.xp(),
                        BigDecimal.valueOf(rule.price()), currency, costs);
                // ① 의도 기록과 출금은 비동기 (메인 스레드에서 Provider DB I/O를 하지 않는다).
                tasks.run(player, connection -> promotions.start(connection, request), start -> settle(id, start),
                        () -> unavailable(player));
            } catch (IllegalStateException error) {
                player.sendMessage(error.getMessage());
            }
        }, () -> unavailable(player));
        return true;
    }

    /** ② [메인] 출금 직후 같은 틱에서 재료 확인·차감·저장, 이어서 ③ 결과 기록을 비동기로 보낸다. */
    private void settle(UUID playerId, PromotionService.Start start) {
        if (start instanceof PromotionService.Start.Duplicate duplicate) {
            var player = plugin.getServer().getPlayer(playerId);
            if (player != null) {
                player.sendMessage(duplicate.existing()
                        .map(tx -> messages.get("living.job.promotion-duplicate-with-id", "tx", tx))
                        .orElseGet(() -> messages.get("living.job.promotion-duplicate")));
            }
            return;
        }
        var started = (PromotionService.Start.Started) start;
        var settlement = promotions.settle(started, inventory(playerId));
        tasks.run(playerId, connection -> promotions.record(connection, started, settlement), result -> {
            var player = plugin.getServer().getPlayer(playerId);
            if (result == PromotionService.Result.HELD) {
                plugin.getLogger().warning(profile.name() + " " + started.request().kind() + " 보류: tx=" + started.txId() + ", player=" + playerId
                        + ", " + settlement + ", debit=" + started.debit());
            }
            if (result == PromotionService.Result.PURCHASED || result == PromotionService.Result.PROMOTED) {
                // 등급을 캐시하는 직업(낚시·농사)이 바로 새 등급을 쓰게 한다.
                plugin.getServer().getPluginManager().callEvent(
                        new kr.shkworld.shktown.listener.living.LicenseGradeChangedEvent(playerId, profile.license(),
                                result == PromotionService.Result.PROMOTED));
            }
            if (player == null) {
                return;
            }
            switch (result) {
                case PURCHASED -> player.sendMessage(messages.get("living.job.license-purchased", "job", profile.name(),
                        "grade", started.request().grade()));
                case PROMOTED -> player.sendMessage(messages.get("living.job.promoted", "job", profile.name(),
                        "grade", started.request().grade() - 1));
                case CANCELLED -> player.sendMessage(messages.get("living.job.promotion-cancelled"));
                case HELD -> player.sendMessage(messages.get("living.job.promotion-held", "tx", started.txId()));
            }
        }, () -> {
            // DEC-007: 결과를 기록하지 못하면 거래는 INTENT로 남고 관리자 확인 대상이 된다. 자동 환불하지 않는다.
            plugin.getLogger().severe(profile.name() + " 승급 결과 기록 실패, 거래가 INTENT로 남음: tx=" + started.txId()
                    + ", player=" + playerId + ", " + settlement + ", debit=" + started.debit());
            var player = plugin.getServer().getPlayer(playerId);
            if (player != null) {
                player.sendMessage(messages.get("living.job.promotion-record-failed", "tx", started.txId()));
            }
        });
    }

    private PromotionInventory inventory(UUID playerId) {
        return new PromotionInventory() {
            @Override
            public boolean online() {
                return plugin.getServer().getPlayer(playerId) != null;
            }

            @Override
            public boolean has(Map<String, Integer> materials) {
                return CustomItems.has(player(), materials);
            }

            @Override
            public void take(Map<String, Integer> materials) {
                CustomItems.take(player(), new HashMap<>(materials));
            }

            @Override
            public void save() {
                player().saveData();
            }

            private Player player() {
                return Objects.requireNonNull(plugin.getServer().getPlayer(playerId), "player offline");
            }
        };
    }

    private void paymentsUnavailable(CommandSender sender) {
        sender.sendMessage(messages.get("living.job.payments-unavailable"));
    }

    private void notReady(CommandSender sender) {
        sender.sendMessage(messages.get("common.not-ready"));
    }

    private void usage(CommandSender sender, String command, Map<String, ?> choices) {
        sender.sendMessage(messages.get("living.job.usage", "command", command,
                "choices", String.join("|", choices.keySet()).toUpperCase(Locale.ROOT)));
    }

    private Economy economy() {
        var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
        if (registration == null) {
            throw new IllegalStateException("Vault 경제 시스템에 연결되어 있지 않습니다.");
        }
        return registration.getProvider();
    }

    private void unavailable(CommandSender sender) {
        sender.sendMessage(messages.get("living.job.unavailable", "job", profile.name()));
    }
}
