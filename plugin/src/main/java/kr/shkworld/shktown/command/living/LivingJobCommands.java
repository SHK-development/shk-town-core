package kr.shkworld.shktown.command.living;

import kr.shkworld.shktown.config.living.LivingJobOffers;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.persistence.living.LivingDeliveryStorage;

import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.license.PromotionInventory;
import kr.shkworld.shktown.service.license.PromotionService;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.task.PlayerTasks;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.math.BigDecimal;
import java.time.LocalDate;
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
     * @param howToGet     라이센스가 없을 때 안내 (튜토리얼 지급 3종과 NPC 취득 종목이 다르다, POLICIES-POL-022)
     */
    public record Profile(LicenseType license, String name, String material, String tool, String toolPurchase,
                   boolean trades, String howToGet) {
        static final String TUTORIAL = "튜토리얼을 완료해 %s 라이센스를 받아주세요.";
        public static final Profile WOODCUTTING = new Profile(LicenseType.WOODCUTTING, "벌목", "원목", "도끼", "도끼구매", true, TUTORIAL);
        public static final Profile MINING = new Profile(LicenseType.MINING, "채광", "광석", "곡괭이", "곡괭이구매", true, TUTORIAL);
        public static final Profile FISHING = new Profile(LicenseType.FISHING, "낚시", "물고기", "낚싯대", "낚싯대구매", true, TUTORIAL);
        public static final Profile FARMING = new Profile(LicenseType.FARMING, "농사", "농작물", "낫", "낫구매", false,
                "%s 라이센스가 필요합니다.");

        public List<String> commands() {
            return trades ? List.of(name, name + "승급", name + "교환", name + "납품") : List.of(name, name + "승급");
        }
    }

    private final JavaPlugin plugin;
    private final Profile profile;
    private final LivingDeliveryStorage storage;
    /** MeowEco가 없으면 null: 승급만 막고 다른 기능은 그대로 쓴다. */
    private final PromotionService promotions;
    private final String currency;
    private final PlayerTasks tasks;
    private final LivingJobOffers offers;
    /** 기존 납품 기록 복사·확인에 실패하면 false: 하루 1회 보장을 확인할 수 없어 납품만 막는다. */
    private final boolean deliveries;
    private final ServiceGate gate;

    public LivingJobCommands(JavaPlugin plugin, Profile profile, LivingDeliveryStorage storage, PromotionService promotions,
                String currency, PlayerTasks tasks, LivingJobOffers offers, boolean deliveries, ServiceGate gate) {
        this.plugin = plugin;
        this.profile = profile;
        this.storage = storage;
        this.promotions = promotions;
        this.currency = currency;
        this.tasks = tasks;
        this.offers = offers;
        this.deliveries = deliveries;
        this.gate = gate;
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
        if (!off.isEmpty()) {
            plugin.getLogger().warning(profile.name() + " 설정에 없어 꺼진 기능: " + String.join(", ", off)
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
                        sender.sendMessage("플레이어만 사용할 수 있습니다.");
                        return true;
                    }
                    if (!gate.accepting()) {
                        sender.sendMessage(ServiceGate.REFUSAL);
                        return true;
                    }
                    if (tasks.busy(player.getUniqueId())) {
                        sender.sendMessage("이전 요청이 처리 중입니다.");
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
        if (args.length > 1 || (args.length == 1 && !args[0].equals(profile.toolPurchase()))) {
            return false;
        }
        var old = storage.legacyFor(profile.license(), player.getUniqueId());
        tasks.run(player, connection -> storage.progress(connection, player.getUniqueId(), profile.license(), old), result -> {
            if (!player.isOnline()) {
                return;
            }
            if (result.isEmpty()) {
                player.sendMessage(profile.howToGet().formatted(profile.name()));
            } else if (args.length == 1) {
                buyTool(player);
            } else {
                var progress = result.get();
                player.sendMessage(profile.name() + " " + progress.grade() + "급 · " + progress.experience() + " XP");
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
            if (!economy().withdrawPlayer(player, offer.get().price()).transactionSuccess()) {
                player.sendMessage("기본 " + profile.tool() + " 구매에 실패했습니다. 잔액을 확인해주세요.");
                return;
            }
            CustomItems.give(player, tool);
            player.saveData();
            player.sendMessage("기본 " + profile.name() + " " + profile.tool() + "를 구매했습니다.");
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
        trade(player, rule, profile.name() + " 부산물을 교환했습니다.");
        return true;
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
        if (!CustomItems.has(player, rule.materials())) {
            player.sendMessage("납품할 " + profile.material() + "이 부족합니다.");
            return true;
        }
        if (rule.box() != null) {
            // 보상 상자 아이템이 없으면 납품권을 예약하기 전에 거절한다 (예약 후 해제 실패로 납품권만 잃는 경우 방지).
            CustomItems.create(rule.box(), 1);
        }
        var id = player.getUniqueId();
        var old = storage.legacyFor(profile.license(), id);
        var zone = delivery.get().zone();
        long day = LocalDate.now(zone).toEpochDay();
        tasks.run(player, connection -> {
            storage.progress(connection, id, profile.license(), old);
            return storage.reserveDay(connection, id, profile.license(), tier, day);
        }, reserved -> {
            if (!reserved) {
                player.sendMessage("이 납품은 오늘 이미 완료했습니다. 00:00에 초기화됩니다.");
                return;
            }
            try {
                if (player.isOnline() && LocalDate.now(zone).toEpochDay() == day
                        && trade(player, rule, "일일 " + profile.name() + " 납품을 완료했습니다.")) {
                    return;
                }
            } catch (IllegalStateException error) {
                player.sendMessage(error.getMessage());
            }
            tasks.run(player, connection -> {
                storage.releaseDay(connection, id, profile.license(), tier, day);
                return null;
            }, ignored -> {}, () -> unavailable(player));
        }, () -> unavailable(player));
        return true;
    }

    private boolean trade(Player player, LivingJobOffers.Trade rule, String message) {
        var materials = rule.materials();
        if (!CustomItems.has(player, materials)) {
            player.sendMessage("필요한 재료가 부족합니다.");
            return false;
        }
        ItemStack box = rule.box() == null ? null : CustomItems.create(rule.box(), 1);
        if (box != null && !fits(player, box)) {
            player.sendMessage("보상 상자를 받을 인벤토리 공간을 비워주세요.");
            return false;
        }
        int money = rule.money();
        if (money > 0 && !economy().depositPlayer(player, money).transactionSuccess()) {
            player.sendMessage("보상금을 지급하지 못했습니다.");
            return false;
        }
        CustomItems.take(player, new HashMap<>(materials));
        if (box != null) {
            CustomItems.give(player, box);
        }
        // 입금 직후 인벤토리 변경을 바로 저장해, 비정상 종료 시 재료가 되돌아오는 구간을 줄인다 (S7 D4, ECONOMY-DEC-008과 같은 원칙).
        player.saveData();
        player.sendMessage(message);
        return true;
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
                player.sendMessage(profile.name() + " 라이센스가 필요합니다.");
                return;
            }
            int grade = result.get().grade();
            var rule = offers.promotions().get(grade);
            if (rule == null) {
                player.sendMessage("현재 최고 숙련도입니다.");
                return;
            }
            try {
                var costs = new HashMap<>(rule.materials());
                if (result.get().experience() < rule.xp() || !CustomItems.has(player, costs)) {
                    player.sendMessage("승급에 필요한 XP 또는 " + profile.material() + "이 부족합니다.");
                    return;
                }
                if (!promotions.paymentsAvailable()) {
                    paymentsUnavailable(player);
                    return;
                }
                // 진행 조회 사이에 종료 준비가 시작됐으면 출금을 시작하지 않는다.
                if (!gate.accepting()) {
                    player.sendMessage(ServiceGate.REFUSAL);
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
                player.sendMessage("처리 중이거나 관리자 확인을 기다리는 승급 거래가 있습니다"
                        + duplicate.existing().map(tx -> " (거래 ID " + tx + ")").orElse("")
                        + ". 결제가 일어나지 않은 거래는 서버가 10~20분 안에 자동으로 정리하고, 그 외에는 관리자가 확인합니다.");
            }
            return;
        }
        var started = (PromotionService.Start.Started) start;
        var settlement = promotions.settle(started, inventory(playerId));
        tasks.run(playerId, connection -> promotions.record(connection, started, settlement), result -> {
            var player = plugin.getServer().getPlayer(playerId);
            if (result == PromotionService.Result.HELD) {
                plugin.getLogger().warning(profile.name() + " 승급 보류: tx=" + started.txId() + ", player=" + playerId
                        + ", " + settlement + ", debit=" + started.debit());
            }
            if (player == null) {
                return;
            }
            switch (result) {
                case PROMOTED -> player.sendMessage(profile.name() + " " + (started.request().grade() - 1) + "급으로 승급했습니다.");
                case CANCELLED -> player.sendMessage("잔액이 부족하거나 결제할 수 없어 승급을 취소했습니다. 돈과 재료는 그대로입니다.");
                case HELD -> player.sendMessage("승급 결제 확인이 필요해 보류되었습니다. 관리자에게 거래 ID를 알려주세요: "
                        + started.txId());
            }
        }, () -> {
            // DEC-007: 결과를 기록하지 못하면 거래는 INTENT로 남고 관리자 확인 대상이 된다. 자동 환불하지 않는다.
            plugin.getLogger().severe(profile.name() + " 승급 결과 기록 실패, 거래가 INTENT로 남음: tx=" + started.txId()
                    + ", player=" + playerId + ", " + settlement + ", debit=" + started.debit());
            var player = plugin.getServer().getPlayer(playerId);
            if (player != null) {
                player.sendMessage("승급 처리 결과를 저장하지 못했습니다. 관리자에게 거래 ID를 알려주세요: " + started.txId());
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

    private static void paymentsUnavailable(CommandSender sender) {
        sender.sendMessage("결제 시스템이 준비되지 않아 지금은 승급할 수 없습니다. 잠시 후 다시 시도해주세요.");
    }

    private static void notReady(CommandSender sender) {
        sender.sendMessage("이 기능은 아직 준비되지 않았습니다.");
    }

    private static void usage(CommandSender sender, String command, Map<String, ?> choices) {
        sender.sendMessage("사용법: /" + command + " <" + String.join("|", choices.keySet()).toUpperCase(Locale.ROOT) + ">");
    }

    private Economy economy() {
        var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
        if (registration == null) {
            throw new IllegalStateException("Vault 경제 시스템에 연결되어 있지 않습니다.");
        }
        return registration.getProvider();
    }

    private static boolean fits(Player player, ItemStack item) {
        for (var stack : player.getInventory().getStorageContents()) {
            if (stack == null || stack.isEmpty() || (stack.isSimilar(item) && stack.getAmount() < item.getMaxStackSize())) {
                return true;
            }
        }
        return false;
    }

    private void unavailable(CommandSender sender) {
        sender.sendMessage(profile.name() + " 요청을 처리하지 못했습니다. 잠시 후 다시 시도해주세요.");
    }
}
