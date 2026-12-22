package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.core.audit.AdminAction;
import kr.shkworld.shktown.core.audit.AdminReasons;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.audit.AdminAudit;
import net.kyori.adventure.text.Component;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** /shkdev preset 명령: 목록·사용법·없는 프리셋·접속 안 한 대상·reset 거부·렌더링과 기록·탭 완성. */
class DevPresetCommandsTest {
    private static final AdminAudit AUDIT = new AdminAudit(null, null,
            new AdminReasons(Map.of("dev", List.of("기능 시험"))), null);
    private static final UUID STEVE_ID = UUID.fromString("11111111-2222-3333-4444-555555555555");

    private final DevPresetRunnerTest.FakeHost host = new DevPresetRunnerTest.FakeHost();
    private final List<String> dispatched = new ArrayList<>();
    private final List<AdminAction> recorded = new ArrayList<>();
    private final List<String> shown = new ArrayList<>();

    private final Server server = (Server) Proxy.newProxyInstance(Server.class.getClassLoader(), new Class<?>[]{Server.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "dispatchCommand" -> dispatched.add((String) args[1]);
                case "getConsoleSender" -> null;
                case "getLogger" -> Logger.getAnonymousLogger();
                case "hashCode" -> 1;
                case "equals" -> proxy == args[0];
                case "toString" -> "server";
                default -> throw new UnsupportedOperationException(method.getName());
            });

    private Player player(String name, UUID id, boolean permitted) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "sendMessage" -> {
                        shown.add(args[0] instanceof Component c ? DevPresetService.plain(c) : String.valueOf(args[0]));
                        yield null;
                    }
                    case "getName" -> name;
                    case "getUniqueId" -> id;
                    case "hasPermission" -> permitted && DevCommands.PERMISSION.equals(args[0]);
                    case "isOp" -> false;
                    case "hashCode" -> name.hashCode();
                    case "equals" -> proxy == args[0];
                    case "toString" -> name;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private final Player steve = player("Steve", STEVE_ID, false);
    private final Player gm = player("Gm", UUID.randomUUID(), true);

    private DevPresets presets() {
        var raw = new LinkedHashMap<String, List<String>>();
        raw.put("p1", List.of("tutorial {target-uuid}", "license {target} {reason}"));
        raw.put("p2", List.of("@p1", "item {target} x"));
        return DevPresets.parse(raw, Logger.getAnonymousLogger()::warning);
    }

    private DevPresetCommands commands(boolean enabled, DevPresets presets) {
        var service = new DevPresetService(server, host, new DevPresets.Options(0, 5, false), Messages.defaults(),
                recorded::add);
        return new DevPresetCommands(null, enabled, presets, service, AUDIT, Messages.defaults(), () -> null,
                () -> List.of("Steve", "Alex"), name -> name.equals("Steve") ? steve : null, null);
    }

    private String shownText() {
        return String.join("\n", shown);
    }

    @Test
    void listShowsEachPresetWithItsLineCount() {
        commands(true, presets()).run(gm, new String[]{"preset", "list"});
        assertTrue(shownText().contains("2개") && shownText().contains("p1") && shownText().contains("2줄")
                && shownText().contains("p2") && shownText().contains("3줄"), shownText());
        shown.clear();
        commands(true, DevPresets.empty()).run(gm, new String[]{"preset", "list"});
        assertTrue(shownText().contains("설정된 프리셋이 없습니다"), shownText());
    }

    @Test
    void missingArgumentsShowTheUsageAndNothingRuns() {
        var commands = commands(true, presets());
        commands.run(gm, new String[]{"preset"});
        commands.run(gm, new String[]{"preset", "p1", "Steve"});
        commands.run(gm, new String[]{"preset", "reset", "Steve"});
        assertEquals(3, shown.stream().filter(text -> text.contains("/shkdev preset")).count(), shownText());
        assertTrue(dispatched.isEmpty());
    }

    @Test
    void anUnknownPresetOrAnOfflineTargetStopsBeforeAnyCommand() {
        var commands = commands(true, presets());
        commands.run(gm, new String[]{"preset", "p9", "Steve", "기능 시험"});
        assertTrue(shownText().contains("없는 프리셋입니다: p9"), shownText());
        commands.run(gm, new String[]{"preset", "p1", "Alex", "기능 시험"});
        assertTrue(shownText().contains("Alex") && shownText().contains("접속 중"), shownText());
        host.runAll();
        assertTrue(dispatched.isEmpty());
        assertTrue(recorded.isEmpty());
    }

    @Test
    void appliesTheLinesWithTheTargetAndTheReasonAndRecordsTheExecutor() {
        commands(true, presets()).run(gm, new String[]{"preset", "p2", "Steve", "기능", "시험"});
        host.runAll();
        assertEquals(List.of("tutorial 11111111-2222-3333-4444-555555555555", "license Steve 기능 시험", "item Steve x"),
                dispatched, "포함(@p1)이 펼쳐지고 {reason}은 여러 단어 사유 그대로");
        // 기록: 자체 기록하지 않는 줄 2개(tutorial·item) + 요약 1개, 모두 실행자(Gm)와 사유
        assertEquals(3, recorded.size());
        for (var action : recorded) {
            assertEquals("Gm", action.actor().name());
            assertEquals("기능 시험", action.reason());
            assertEquals("dev.preset", action.action());
            assertEquals(STEVE_ID, action.targetId());
        }
        assertTrue(recorded.get(2).detail().contains("프리셋 p2 완료"), recorded.get(2).detail());
    }

    @Test
    void resetIsRefusedWhenDevCommandsAreOff() {
        // 목적: 운영 서버에서 계정 초기화가 새어 나가지 않는다. 대상 확인·사유 요구·DB 접근까지 가지 않고 막는다.
        commands(false, presets()).run(gm, new String[]{"preset", "reset", "Steve", "기능 시험"});
        assertTrue(shownText().contains("꺼져 있습니다"), shownText());
        host.runAll();
        assertTrue(dispatched.isEmpty());
        assertTrue(recorded.isEmpty());
    }

    @Test
    void devCommandsRefuseEveryPresetSubcommandWhenOff() {
        var dev = new DevCommands(null, false, () -> null, () -> List.of(), AUDIT);
        dev.presets(commands(true, presets()));
        dev.onCommand(gm, null, "shkdev", new String[]{"preset", "reset", "Steve", "기능 시험"});
        dev.onCommand(gm, null, "shkdev", new String[]{"preset", "p1", "Steve", "기능 시험"});
        assertEquals(2, shown.stream().filter(text -> text.contains("꺼져 있습니다")).count(), shownText());
        host.runAll();
        assertTrue(dispatched.isEmpty());
    }

    @Test
    void resetNeedsADatabaseBeforeItChangesAnything() {
        // 목적: 경제·DB가 없으면 해임 명령조차 실행하지 않는다 (일부만 적용되는 상태를 만들지 않는다).
        commands(true, presets()).run(gm, new String[]{"preset", "reset", "Steve", "기능 시험"});
        assertTrue(shownText().contains("Core DB"), shownText());
        host.runAll();
        assertTrue(dispatched.isEmpty());
    }

    @Test
    void tabCompletionOffersPresetsReservedWordsPlayersAndReasons() {
        var dev = new DevCommands(null, true, () -> null, () -> List.of(), AUDIT);
        dev.presets(commands(true, presets()));
        assertTrue(DevCommands.SUBCOMMANDS.contains("preset"));
        assertEquals(List.of("p1", "p2", "list", "reset"), dev.onTabComplete(gm, null, "shkdev", new String[]{"preset", ""}));
        assertEquals(List.of("p1"), dev.onTabComplete(gm, null, "shkdev", new String[]{"preset", "p1"}));
        assertEquals(List.of("Steve", "Alex"), dev.onTabComplete(gm, null, "shkdev", new String[]{"preset", "p1", ""}));
        assertEquals(List.of("Alex"), dev.onTabComplete(gm, null, "shkdev", new String[]{"preset", "reset", "A"}));
        assertEquals(List.of(), dev.onTabComplete(gm, null, "shkdev", new String[]{"preset", "list", ""}));
        assertEquals(List.of("기능 시험"), dev.onTabComplete(gm, null, "shkdev", new String[]{"preset", "p1", "Steve", ""}));
        assertEquals(List.of("기능 시험"), dev.onTabComplete(gm, null, "shkdev", new String[]{"preset", "reset", "Steve", ""}));
        assertEquals(List.of(), dev.onTabComplete(gm, null, "shkdev", new String[]{"preset", "list", "x", ""}), "list는 사유가 없다");
        assertEquals(List.of(), new DevCommands(null, true, () -> null, () -> List.of(), AUDIT)
                .onTabComplete(gm, null, "shkdev", new String[]{"preset", ""}), "프리셋 기능이 붙지 않았으면 후보 없음");
    }

    @Test
    void reasonStartsAtTheFourthArgumentExceptForList() {
        assertEquals(3, DevCommands.reasonFrom(new String[]{"preset", "p1", "Steve", "시험"}));
        assertEquals(3, DevCommands.reasonFrom(new String[]{"preset", "reset", "Steve", "시험"}));
        assertEquals(-1, DevCommands.reasonFrom(new String[]{"preset", "list"}));
    }
}
