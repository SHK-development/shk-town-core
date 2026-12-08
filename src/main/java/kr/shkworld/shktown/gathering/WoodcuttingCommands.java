package kr.shkworld.shktown.gathering;

import kr.shkworld.shktown.license.LicenseType;
import kr.shkworld.shktown.license.promotion.PromotionInventory;
import kr.shkworld.shktown.license.promotion.PromotionService;
import kr.shkworld.shktown.platform.task.PlayerTasks;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

final class WoodcuttingCommands {
    private final JavaPlugin plugin;
    private final GatheringStorage storage;
    /** MeowEco가 없으면 null: 승급만 막고 다른 벌목 기능은 그대로 쓴다. */
    private final PromotionService promotions;
    private final String currency;
    private final PlayerTasks tasks;
    private final ConfigurationSection config;
    private final ZoneId dayZone;
    /** 기존 납품 기록 복사·확인에 실패하면 false: 하루 1회 보장을 확인할 수 없어 납품만 막는다. */
    private final boolean deliveries;

    WoodcuttingCommands(JavaPlugin plugin, GatheringStorage storage, PromotionService promotions, String currency,
                        PlayerTasks tasks,
                        ConfigurationSection config, boolean deliveries) {
        this.plugin = plugin;
        this.storage = storage;
        this.promotions = promotions;
        this.currency = currency;
        this.tasks = tasks;
        this.config = config;
        this.dayZone = ZoneId.of(GatheringRules.required(config, "delivery.timezone"));
        this.deliveries = deliveries;
    }

    void enable() {
        bind("벌목");
        bind("벌목교환");
        bind("벌목납품");
        bind("벌목승급");
    }

    private void bind(String name) {
        Objects.requireNonNull(plugin.getCommand(name)).setExecutor((sender, command, label, args) -> {
            if (!(sender instanceof Player player)) {
                sender.sendMessage("플레이어만 사용할 수 있습니다.");
                return true;
            }
            if (tasks.busy(player.getUniqueId())) {
                sender.sendMessage("이전 요청이 처리 중입니다.");
                return true;
            }
            try {
                return switch (name) {
                    case "벌목" -> overview(player, args);
                    case "벌목교환" -> exchange(player, args);
                    case "벌목납품" -> delivery(player, args);
                    case "벌목승급" -> promote(player, args);
                    default -> false;
                };
            } catch (IllegalStateException error) {
                sender.sendMessage(error.getMessage());
                return true;
            }
        });
    }

    private boolean overview(Player player, String[] args) {
        if (args.length > 1 || (args.length == 1 && !args[0].equals("도끼구매"))) {
            return false;
        }
        var old = storage.readLegacy(player.getUniqueId());
        tasks.run(player, connection -> storage.progress(connection, player.getUniqueId(), LicenseType.WOODCUTTING, old), result -> {
            if (!player.isOnline()) {
                return;
            }
            if (result.isEmpty()) {
                player.sendMessage("튜토리얼을 완료해 벌목 라이센스를 받아주세요.");
            } else if (args.length == 1) {
                try {
                    var axe = GatheringItems.create(GatheringRules.required(config, "basic-axe.item"), 1);
                    int price = config.getInt("basic-axe.price");
                    if (!economy().withdrawPlayer(player, price).transactionSuccess()) {
                        player.sendMessage("기본 도끼 구매에 실패했습니다. 잔액을 확인해주세요.");
                        return;
                    }
                    GatheringItems.give(player, axe);
                    player.sendMessage("기본 벌목 도끼를 구매했습니다.");
                } catch (IllegalStateException error) {
                    player.sendMessage(error.getMessage());
                }
            } else {
                var progress = result.get();
                player.sendMessage("벌목 " + progress.grade() + "급 · " + progress.experience() + " XP");
            }
        }, () -> unavailable(player));
        return true;
    }

    private boolean exchange(Player player, String[] args) {
        if (args.length != 1 || !args[0].matches("사과|묘목|버섯")) {
            return false;
        }
        var rule = config.getConfigurationSection("exchanges." + args[0]);
        if (rule == null) {
            return false;
        }
        trade(player, rule, "벌목 부산물을 교환했습니다.");
        return true;
    }

    private boolean delivery(Player player, String[] args) {
        if (args.length != 1 || !args[0].matches("[EeDdCc]")) {
            return false;
        }
        String tier = args[0].toLowerCase(Locale.ROOT);
        var rule = config.getConfigurationSection("delivery.ends." + tier);
        if (rule == null) {
            return false;
        }
        if (!deliveries) {
            player.sendMessage("일일 납품 기능이 준비되지 않았습니다. 관리자에게 문의해주세요.");
            return true;
        }
        if (!GatheringItems.has(player, materials(rule))) {
            player.sendMessage("납품할 원목이 부족합니다.");
            return true;
        }
        var id = player.getUniqueId();
        var old = storage.readLegacy(id);
        long day = LocalDate.now(dayZone).toEpochDay();
        tasks.run(player, connection -> {
            storage.progress(connection, id, LicenseType.WOODCUTTING, old);
            return storage.reserveDay(connection, id, LicenseType.WOODCUTTING, tier, day);
        }, reserved -> {
            if (!reserved) {
                player.sendMessage("이 등급의 원목은 오늘 이미 납품했습니다.");
                return;
            }
            try {
                if (player.isOnline() && LocalDate.now(dayZone).toEpochDay() == day
                        && trade(player, rule, "일일 원목 납품을 완료했습니다.")) {
                    return;
                }
            } catch (IllegalStateException error) {
                player.sendMessage(error.getMessage());
            }
            tasks.run(player, connection -> {
                storage.releaseDay(connection, id, LicenseType.WOODCUTTING, tier, day);
                return null;
            }, ignored -> {}, () -> unavailable(player));
        }, () -> unavailable(player));
        return true;
    }

    private boolean trade(Player player, ConfigurationSection rule, String message) {
        var materials = materials(rule);
        if (!GatheringItems.has(player, materials)) {
            player.sendMessage("필요한 재료가 부족합니다.");
            return false;
        }
        String boxId = rule.getString("box");
        ItemStack box = boxId == null ? null : GatheringItems.create(boxId, 1);
        if (box != null && !fits(player, box)) {
            player.sendMessage("보상 상자를 받을 인벤토리 공간을 비워주세요.");
            return false;
        }
        int money = rule.getInt("money");
        if (money > 0 && !economy().depositPlayer(player, money).transactionSuccess()) {
            player.sendMessage("보상금을 지급하지 못했습니다.");
            return false;
        }
        GatheringItems.take(player, new HashMap<>(materials));
        if (box != null) {
            GatheringItems.give(player, box);
        }
        player.sendMessage(message);
        return true;
    }

    private boolean promote(Player player, String[] args) {
        if (args.length != 0) {
            return false;
        }
        if (promotions == null || !promotions.paymentsAvailable()) {
            paymentsUnavailable(player);
            return true;
        }
        var id = player.getUniqueId();
        var old = storage.readLegacy(id);
        tasks.run(player, connection -> storage.progress(connection, id, LicenseType.WOODCUTTING, old), result -> {
            if (!player.isOnline()) {
                return;
            }
            if (result.isEmpty()) {
                player.sendMessage("벌목 라이센스가 필요합니다.");
                return;
            }
            int grade = result.get().grade();
            var rule = config.getConfigurationSection("promotions." + grade);
            if (rule == null) {
                player.sendMessage("현재 최고 숙련도입니다.");
                return;
            }
            try {
                var costs = new HashMap<String, Integer>();
                var section = Objects.requireNonNull(rule.getConfigurationSection("materials"));
                section.getKeys(false).forEach(key -> costs.put(key, positive(section, key)));
                int xp = positive(rule, "xp");
                int price = positive(rule, "price");
                if (result.get().experience() < xp || !GatheringItems.has(player, costs)) {
                    player.sendMessage("승급에 필요한 XP 또는 원목이 부족합니다.");
                    return;
                }
                if (!promotions.paymentsAvailable()) {
                    paymentsUnavailable(player);
                    return;
                }
                var request = new PromotionService.Request(id, LicenseType.WOODCUTTING, grade, xp,
                        BigDecimal.valueOf(price), currency, costs);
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
                plugin.getLogger().warning("벌목 승급 보류: tx=" + started.txId() + ", player=" + playerId
                        + ", " + settlement + ", debit=" + started.debit());
            }
            if (player == null) {
                return;
            }
            switch (result) {
                case PROMOTED -> player.sendMessage("벌목 " + (started.request().grade() - 1) + "급으로 승급했습니다.");
                case CANCELLED -> player.sendMessage("잔액이 부족하거나 결제할 수 없어 승급을 취소했습니다. 돈과 재료는 그대로입니다.");
                case HELD -> player.sendMessage("승급 결제 확인이 필요해 보류되었습니다. 관리자에게 거래 ID를 알려주세요: "
                        + started.txId());
            }
        }, () -> {
            // DEC-007: 결과를 기록하지 못하면 거래는 INTENT로 남고 관리자 확인 대상이 된다. 자동 환불하지 않는다.
            plugin.getLogger().severe("벌목 승급 결과 기록 실패, 거래가 INTENT로 남음: tx=" + started.txId()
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
                return GatheringItems.has(player(), materials);
            }

            @Override
            public void take(Map<String, Integer> materials) {
                GatheringItems.take(player(), new HashMap<>(materials));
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

    private Economy economy() {
        var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
        if (registration == null) {
            throw new IllegalStateException("Vault 경제 시스템에 연결되어 있지 않습니다.");
        }
        return registration.getProvider();
    }

    private static Map<String, Integer> materials(ConfigurationSection rule) {
        return Map.of(GatheringRules.required(rule, "item"), positive(rule, "amount"));
    }

    private static int positive(ConfigurationSection rule, String path) {
        int value = rule.getInt(path);
        if (value <= 0) {
            throw new IllegalStateException("양수 설정이 필요합니다: " + rule.getCurrentPath() + "." + path);
        }
        return value;
    }

    private static boolean fits(Player player, ItemStack item) {
        for (var stack : player.getInventory().getStorageContents()) {
            if (stack == null || stack.isEmpty() || (stack.isSimilar(item) && stack.getAmount() < item.getMaxStackSize())) {
                return true;
            }
        }
        return false;
    }

    private static void unavailable(CommandSender sender) {
        sender.sendMessage("벌목 요청을 처리하지 못했습니다. 잠시 후 다시 시도해주세요.");
    }
}
