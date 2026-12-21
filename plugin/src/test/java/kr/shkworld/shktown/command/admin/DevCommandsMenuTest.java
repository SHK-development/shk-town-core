package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.core.audit.AdminAction;
import kr.shkworld.shktown.core.audit.AdminReasons;
import kr.shkworld.shktown.service.audit.AdminAudit;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 인자 없는 /shkdev가 GUI를 여는 조건, GUI 동작이 남기는 운영 행위 기록의 경로·사유. */
class DevCommandsMenuTest {
    private static final AdminAudit AUDIT = new AdminAudit(null, null, new AdminReasons(Map.of()), null);
    private static final UUID ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private static Player player(boolean permitted, List<String> messages) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "hasPermission" -> permitted && DevCommands.PERMISSION.equals(args[0]);
                    case "getUniqueId" -> ID;
                    case "getName" -> "Dev";
                    case "sendMessage" -> {
                        messages.add(String.valueOf(args[0]));
                        yield null;
                    }
                    case "hashCode" -> 1;
                    case "equals" -> proxy == args[0];
                    case "toString" -> "player";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static DevCommands commands(boolean enabled) {
        return new DevCommands(null, enabled, () -> null, List::of, AUDIT);
    }

    @Test
    void noArgumentsOpensTheMenuInsteadOfUsage() {
        var opened = new ArrayList<Player>();
        var messages = new ArrayList<String>();
        var commands = commands(true);
        commands.menu(opened::add, "개발 GUI");
        var player = player(true, messages);
        assertTrue(commands.onCommand(player, null, "shkdev", new String[0]));
        assertEquals(List.of(player), opened);
        assertTrue(messages.isEmpty(), "사용법 대신 GUI");
    }

    @Test
    void subcommandsStillWorkAndDoNotOpenTheMenu() {
        var opened = new ArrayList<Player>();
        var messages = new ArrayList<String>();
        var commands = commands(true);
        commands.menu(opened::add, "개발 GUI");
        commands.onCommand(player(true, messages), null, "shkdev", new String[]{"unknown"});
        assertTrue(opened.isEmpty());
        assertTrue(messages.get(0).contains("/shkdev give"), messages.toString());
    }

    @Test
    void disabledCommandNeverOpensTheMenu() {
        var opened = new ArrayList<Player>();
        var messages = new ArrayList<String>();
        var commands = commands(false);
        commands.menu(opened::add, "개발 GUI");
        commands.onCommand(player(true, messages), null, "shkdev", new String[0]);
        assertTrue(opened.isEmpty());
        assertEquals(1, messages.size());
    }

    @Test
    void withoutAMenuTheUsageIsShown() {
        var messages = new ArrayList<String>();
        commands(true).onCommand(player(true, messages), null, "shkdev", new String[0]);
        assertTrue(messages.get(0).contains("/shkdev money"), messages.toString());
    }

    @Test
    void menuIsUsableOnlyWhenEnabledAndPermitted() {
        assertTrue(commands(true).canUse(player(true, new ArrayList<>())));
        assertEquals(false, commands(true).canUse(player(false, new ArrayList<>())));
        assertEquals(false, commands(false).canUse(player(true, new ArrayList<>())));
    }

    @Test
    void guiActionsRecordThroughTheSameAuditWithTheFixedReasonAndGuiSource() {
        var commands = commands(true);
        commands.menu(player -> { }, "개발 GUI");
        var request = commands.guiRequest(player(true, new ArrayList<>()), "dev.money");
        assertEquals(AdminAction.GUI, request.source());
        assertEquals("dev.money", request.action());
        assertEquals("개발 GUI", request.reason());
        assertEquals(ID, request.actor().id());
    }

    @Test
    void aBlankGuiReasonIsRefusedLikeACommandWithoutAReason() {
        var commands = new DevCommands(null, true, () -> null, List::of,
                new AdminAudit(null, null, new AdminReasons(Map.of()), kr.shkworld.shktown.message.Messages.defaults()));
        commands.menu(player -> { }, " ");
        var messages = new ArrayList<String>();
        assertEquals(null, commands.guiRequest(player(true, messages), "dev.give"));
        assertEquals(1, messages.size(), "사유 안내가 나가고 동작은 하지 않는다");
    }
}
