package kr.shkworld.shktown.gathering;

import kr.shkworld.shktown.license.LicenseType;
import kr.shkworld.shktown.license.life.LifeLicenseRepository;
import kr.shkworld.shktown.platform.task.PlayerTasks;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

final class WoodcuttingCommands {
    private final JavaPlugin plugin;
    private final GatheringStorage storage;
    private final LifeLicenseRepository licenses;
    private final PlayerTasks tasks;
    private final ConfigurationSection config;
    private final ZoneId dayZone;

    WoodcuttingCommands(JavaPlugin plugin, GatheringStorage storage, LifeLicenseRepository licenses, PlayerTasks tasks,
                        ConfigurationSection config) {
        this.plugin = plugin;
        this.storage = storage;
        this.licenses = licenses;
        this.tasks = tasks;
        this.config = config;
        this.dayZone = ZoneId.of(GatheringRules.required(config, "delivery.timezone"));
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
        if (!GatheringItems.has(player, materials(rule))) {
            player.sendMessage("납품할 원목이 부족합니다.");
            return true;
        }
        var id = player.getUniqueId();
        var old = storage.readLegacy(id);
        long day = LocalDate.now(dayZone).toEpochDay();
        tasks.run(player, connection -> {
            storage.progress(connection, id, LicenseType.WOODCUTTING, old);
            return storage.reserveDay(connection, id, tier, day);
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
                storage.releaseDay(connection, id, tier, day);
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
                var refundItems = costs.entrySet().stream()
                        .map(entry -> GatheringItems.create(entry.getKey(), entry.getValue())).toList();
                var account = economy();
                if (!account.withdrawPlayer(player, price).transactionSuccess()) {
                    player.sendMessage("승급 비용을 출금하지 못했습니다.");
                    return;
                }
                GatheringItems.take(player, new HashMap<>(costs));
                var location = player.getLocation();
                Runnable refund = () -> {
                    if (!account.depositPlayer(player, price).transactionSuccess()) {
                        plugin.getLogger().severe("벌목 승급 비용 환불 실패: " + id + " / " + price);
                    }
                    var current = plugin.getServer().getPlayer(id);
                    if (current == null) {
                        refundItems.forEach(item -> location.getWorld().dropItemNaturally(location, item));
                    } else {
                        refundItems.forEach(item -> GatheringItems.give(current, item));
                        unavailable(current);
                    }
                };
                tasks.run(player, connection -> licenses.promote(connection, id, LicenseType.WOODCUTTING, grade, xp), promoted -> {
                    if (promoted) {
                        player.sendMessage("벌목 " + (grade - 1) + "급으로 승급했습니다.");
                    } else {
                        refund.run();
                    }
                }, refund);
            } catch (IllegalStateException error) {
                player.sendMessage(error.getMessage());
            }
        }, () -> unavailable(player));
        return true;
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
