package kr.shkworld.shktown.command.admin;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** /shkdev 탭 완성 (2026-12-15 공동 검수 D4): 실제로 받는 인자만, 꺼져 있거나 권한이 없으면 아무것도 보이지 않는다. */
class DevCommandsTabTest {
    private static final List<String> ITEMS = List.of("shktown:slaughter_ticket", "shktown:fishing_rod_basic", "default:topaz");

    private static Player player(boolean permitted) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "hasPermission" -> permitted && DevCommands.PERMISSION.equals(args[0]);
                    case "isOp" -> false;
                    case "hashCode" -> 1;
                    case "equals" -> proxy == args[0];
                    case "toString" -> "player";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static List<String> complete(boolean enabled, CommandSender sender, String... args) {
        return new DevCommands(null, enabled, () -> null, () -> ITEMS).onTabComplete(sender, null, "shkdev", args);
    }

    private static List<String> complete(String... args) {
        return complete(true, player(true), args);
    }

    @Test
    void subcommandsAndArgumentsComeFromWhatTheExecutorAccepts() {
        assertEquals(DevCommands.SUBCOMMANDS, complete(""));
        assertEquals(List.of("give", "grade"), complete("g"));
        assertEquals(List.of("woodcutting", "mining", "fishing", "farming", "gathering", "skinning"), complete("grade", ""),
                "생활 라이센스 전체, 전문(목공·제련)은 grade가 받지 않음");
        assertEquals(List.of("9", "8", "7", "6", "5", "4", "3", "2", "1"), complete("grade", "fishing", ""));
        assertEquals(List.of("0"), complete("grade", "fishing", "9", ""));
        assertEquals(List.of(), complete("grade", "fishing", "9", "0", ""), "인자 끝");
        assertEquals(List.of("set", "add", "take"), complete("money", ""));
        assertEquals(List.of("untradable"), complete("give", "shktown:slaughter_ticket", "1", ""));
        for (var none : List.of("fill", "empty", "reset-daily", "unknown")) {
            assertEquals(List.of(), complete(none, ""), none);
        }
    }

    @Test
    void itemIdsAreTheRegisteredOnesAndMatchByNameToo() {
        assertEquals(ITEMS, complete("give", ""));
        assertEquals(List.of("shktown:slaughter_ticket"), complete("give", "slau"), "namespace 없이 이름으로");
        assertEquals(List.of("shktown:slaughter_ticket", "shktown:fishing_rod_basic"), complete("give", "shktown:"));
        assertEquals(List.of("shktown:fishing_rod_basic"), complete("give", "SHKTOWN:F"), "대소문자 무시");
    }

    @Test
    void nothingIsSuggestedWhenDisabledWithoutPermissionOrFromTheConsole() {
        assertTrue(complete(false, player(true), "").isEmpty(), "dev-commands.enabled=false");
        assertTrue(complete(false, player(true), "give", "").isEmpty());
        assertTrue(complete(true, player(false), "").isEmpty(), "shktown.dev 없음");
        assertTrue(complete(true, player(false), "give", "").isEmpty());
        CommandSender console = (CommandSender) Proxy.newProxyInstance(CommandSender.class.getClassLoader(),
                new Class<?>[]{CommandSender.class}, (proxy, method, args) -> method.getName().equals("hasPermission") ? true : null);
        assertTrue(complete(true, console, "").isEmpty(), "플레이어만 실행할 수 있으므로 콘솔에도 후보 없음");
    }
}
