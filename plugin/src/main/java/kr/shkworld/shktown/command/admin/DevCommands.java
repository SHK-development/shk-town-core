package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.integration.craftengine.CustomItems;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Arrays;

/**
 * 개발 서버 전용 테스트 명령 (S13 확정 정책). config.yml의 dev-commands.enabled가 true일 때만 동작하고(기본 꺼짐, 운영 서버는 켜지 않는다)
 * shktown.dev 권한이 필요하다. 이후 콘텐츠를 개발할 때 필요한 테스트 명령을 이 클래스에 하위 명령으로 추가한다.
 */
public final class DevCommands implements CommandExecutor {
    private final JavaPlugin plugin;
    private final boolean enabled;
    private final java.util.function.Supplier<javax.sql.DataSource> database;

    public DevCommands(JavaPlugin plugin, boolean enabled, java.util.function.Supplier<javax.sql.DataSource> database) {
        this.plugin = plugin;
        this.enabled = enabled;
        this.database = database;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!enabled) {
            sender.sendMessage("개발용 테스트 명령이 꺼져 있습니다. (config.yml dev-commands.enabled)");
            return true;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage("플레이어만 사용할 수 있습니다.");
            return true;
        }
        if (args.length == 0) {
            return usage(player);
        }
        switch (args[0]) {
            case "give" -> give(player, args);
            case "fill" -> fill(player);
            case "empty" -> empty(player);
            case "money" -> money(player, args);
            case "grade" -> grade(player, args);
            case "reset-daily" -> resetDaily(player);
            default -> usage(player);
        }
        return true;
    }

    private boolean usage(Player player) {
        player.sendMessage("""
                /shkdev give <아이템ID> [수량] [untradable]  CraftEngine 아이템 지급, 끝에 untradable을 붙이면 거래 불가 표식 (예: shktown:slaughter_ticket 1 untradable)
                /shkdev fill  인벤토리의 빈 칸을 흙으로 가득 채움 (공간 부족 테스트)
                /shkdev empty  인벤토리(핫바 포함)를 비움
                /shkdev money <set|add|take> <금액>  잔액 조정
                /shkdev grade <직업> <등급 1~9> [경험치]  생활 라이센스 등급·경험치 설정 (이미 취득한 직업만)
                /shkdev reset-daily  내 일일 납품·도축 입장/구매 제한 초기화""");
        return true;
    }

    private void give(Player player, String[] args) {
        if (args.length < 2) {
            usage(player);
            return;
        }
        int amount = args.length > 2 ? parse(args[2], 1) : 1;
        try {
            var item = CustomItems.create(args[1], amount);
            if (args.length > 3 && args[3].equalsIgnoreCase("untradable")) {
                item = kr.shkworld.shktown.service.item.Untradable.mark(item); // 거래 불가 차단 테스트용
            }
            int dropped = CustomItems.give(player, item);
            player.sendMessage(args[1] + " ×" + amount + " 지급" + (dropped > 0 ? " (초과 " + dropped + "개는 바닥에 드롭)" : ""));
        } catch (IllegalStateException error) {
            player.sendMessage(error.getMessage());
        }
    }

    private void fill(Player player) {
        var inventory = player.getInventory();
        var contents = inventory.getStorageContents();
        for (int slot = 0; slot < contents.length; slot++) {
            if (contents[slot] == null || contents[slot].isEmpty()) {
                inventory.setItem(slot, new ItemStack(Material.DIRT, 64));
            }
        }
        player.sendMessage("빈 칸을 흙으로 채웠습니다.");
    }

    private void empty(Player player) {
        var inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getStorageContents().length; slot++) {
            inventory.clear(slot);
        }
        player.sendMessage("인벤토리를 비웠습니다.");
    }

    private void money(Player player, String[] args) {
        var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
        if (registration == null || args.length < 3) {
            player.sendMessage(registration == null ? "Vault 경제 시스템에 연결되어 있지 않습니다." : "/shkdev money <set|add|take> <금액>");
            return;
        }
        var economy = registration.getProvider();
        long amount = parse(args[2], -1);
        if (amount < 0) {
            player.sendMessage("금액은 0 이상의 정수여야 합니다.");
            return;
        }
        double balance = economy.getBalance(player);
        switch (args[1]) {
            case "add" -> economy.depositPlayer(player, amount);
            case "take" -> economy.withdrawPlayer(player, Math.min(amount, balance));
            case "set" -> {
                if (amount >= balance) {
                    economy.depositPlayer(player, amount - balance);
                } else {
                    economy.withdrawPlayer(player, balance - amount);
                }
            }
            default -> {
                player.sendMessage("/shkdev money <set|add|take> <금액>");
                return;
            }
        }
        player.sendMessage("잔액: " + (long) economy.getBalance(player));
    }

    private static final java.util.List<String> JOBS =
            java.util.List.of("woodcutting", "mining", "fishing", "farming", "gathering", "skinning");

    /** DB 작업은 메인 스레드를 막지 않도록 비동기로 실행하고 결과만 메인 스레드에서 알린다. */
    private void async(Player player, java.util.function.Supplier<String> work) {
        var source = database.get();
        if (source == null) {
            player.sendMessage("Core DB에 연결되어 있지 않습니다.");
            return;
        }
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            String message;
            try {
                message = work.get();
            } catch (RuntimeException error) {
                message = "실패: " + error.getMessage();
            }
            String shown = message;
            plugin.getServer().getScheduler().runTask(plugin, () -> player.sendMessage(shown));
        });
    }

    private void grade(Player player, String[] args) {
        int grade = args.length > 2 ? parse(args[2], -1) : -1;
        if (args.length < 3 || !JOBS.contains(args[1]) || grade < 1 || grade > 9) {
            player.sendMessage("/shkdev grade <" + String.join("|", JOBS) + "> <등급 1~9> [경험치]");
            return;
        }
        int xp = args.length > 3 ? parse(args[3], -1) : 0;
        if (xp < 0) {
            player.sendMessage("경험치는 0 이상의 정수여야 합니다.");
            return;
        }
        var source = database.get();
        async(player, () -> {
            try (var connection = source.getConnection();
                 var statement = connection.prepareStatement(
                         "UPDATE life_license_progress SET grade = ?, experience = ? WHERE player_uuid = ? AND license_id = ?")) {
                statement.setInt(1, grade);
                statement.setInt(2, xp);
                statement.setString(3, player.getUniqueId().toString());
                statement.setString(4, args[1]);
                return statement.executeUpdate() == 1 ? args[1] + " 등급 " + grade + ", 경험치 " + xp + "로 설정"
                        : args[1] + " 라이센스가 없습니다. 먼저 /shklicense give로 지급하세요.";
            } catch (java.sql.SQLException error) {
                throw new IllegalStateException(error.getMessage(), error);
            }
        });
    }

    private void resetDaily(Player player) {
        var source = database.get();
        async(player, () -> {
            int rows = 0;
            try (var connection = source.getConnection()) {
                for (var sql : java.util.List.of("DELETE FROM life_deliveries WHERE player_uuid = ?",
                        "DELETE FROM slaughter_daily WHERE player_uuid = ?")) {
                    try (var statement = connection.prepareStatement(sql)) {
                        statement.setString(1, player.getUniqueId().toString());
                        rows += statement.executeUpdate();
                    }
                }
                return "일일 제한 기록 " + rows + "건 초기화 (납품·도축 입장/구매)";
            } catch (java.sql.SQLException error) {
                throw new IllegalStateException(error.getMessage(), error);
            }
        });
    }

    private static int parse(String text, int fallback) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException error) {
            return fallback;
        }
    }
}
