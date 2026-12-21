package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.core.audit.AdminAction;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.audit.AdminAudit;
import net.kyori.adventure.text.Component;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 프리셋 실행 서비스: 줄 실행·실패 중단·출력 전달·운영 행위 기록 (서버 없이 가짜 서버로). */
class DevPresetServiceTest {
    private final DevPresetRunnerTest.FakeHost host = new DevPresetRunnerTest.FakeHost();
    private final List<String> dispatched = new ArrayList<>();
    private final List<String> shown = new ArrayList<>();
    private final List<AdminAction> recorded = new ArrayList<>();
    private final UUID target = UUID.randomUUID();
    private final AdminAudit.Request request = new AdminAudit.Request(
            AdminAction.Actor.console(), AdminAction.COMMAND, "dev.preset", "기능 시험");
    private BiPredicate<CommandSender, String> onDispatch = (sender, line) -> true;

    private final Server server = (Server) Proxy.newProxyInstance(Server.class.getClassLoader(), new Class<?>[]{Server.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "dispatchCommand" -> {
                    dispatched.add((String) args[1]);
                    yield onDispatch.test((CommandSender) args[0], (String) args[1]);
                }
                case "getConsoleSender" -> null;
                case "getLogger" -> Logger.getAnonymousLogger();
                case "hashCode" -> 1;
                case "equals" -> proxy == args[0];
                case "toString" -> "server";
                default -> throw new UnsupportedOperationException(method.getName());
            });

    private final CommandSender executor = (CommandSender) Proxy.newProxyInstance(CommandSender.class.getClassLoader(),
            new Class<?>[]{CommandSender.class}, (proxy, method, args) -> {
                if (method.getName().equals("sendMessage") && args != null && args[0] instanceof Component component) {
                    shown.add(DevPresetService.plain(component));
                } else if (method.getName().equals("sendMessage") && args != null && args[0] instanceof String text) {
                    shown.add(text);
                }
                return null;
            });

    private DevPresetService service(boolean capture) {
        return new DevPresetService(server, host, new DevPresets.Options(0, 5, capture), Messages.defaults(),
                recorded::add);
    }

    private boolean start(DevPresetService service, List<DevPresetRunner.Step> steps) {
        var started = service.start(executor, target, "Steve", "preset", "프리셋 p1", steps, request);
        host.runAll();
        return started;
    }

    @Test
    void runsLinesAsConsoleInOrderRecordsOnlyTheNonSelfAuditedLinesAndASummary() {
        var service = service(false);
        assertTrue(start(service, List.of(
                service.consoleStep("shklicense give Steve mining 기능 시험", true),
                service.consoleStep("ce item give Steve shktown:log_e", false),
                service.consoleStep("shkbank reward Steve 1 admin 기능 시험", true))));
        assertEquals(List.of("shklicense give Steve mining 기능 시험", "ce item give Steve shktown:log_e",
                "shkbank reward Steve 1 admin 기능 시험"), dispatched);
        assertEquals(2, recorded.size(), "자체 기록하지 않는 한 줄 + 요약");
        assertTrue(recorded.get(0).detail().contains("2/3") && recorded.get(0).detail().contains("ce item give"));
        assertTrue(recorded.get(1).detail().contains("완료"), recorded.get(1).detail());
        assertEquals("Steve", recorded.get(1).target());
        assertEquals(target, recorded.get(1).targetId());
        assertEquals("기능 시험", recorded.get(1).reason());
        assertEquals(AdminAction.COMMAND, recorded.get(1).source());
        assertTrue(shown.get(0).contains("프리셋 p1") && shown.get(0).contains("Steve"), shown.toString());
        assertTrue(shown.get(shown.size() - 1).contains("완료"), shown.toString());
    }

    @Test
    void stopsAtTheLineTheServerRejectsTellsWhichOneAndNeverRunsTheRest() {
        var service = service(false);
        onDispatch = (sender, line) -> !line.startsWith("nope");
        start(service, List.of(service.consoleStep("a", true), service.consoleStep("nope Steve", true),
                service.consoleStep("c", true)));
        assertEquals(List.of("a", "nope Steve"), dispatched, "세 번째 줄은 실행하지 않는다");
        var text = String.join("\n", shown);
        assertTrue(text.contains("2/3 실패") && text.contains("nope Steve"), text);
        assertTrue(text.contains("중단") && text.contains("앞의 1줄"), text);
        assertEquals(1, recorded.size(), "실패해도 요약은 남는다");
        assertTrue(recorded.get(0).detail().contains("중단") && recorded.get(0).detail().contains("2/3"),
                recorded.get(0).detail());
    }

    @Test
    void anExceptionFromTheCommandIsAFailureAndStops() {
        var service = service(false);
        onDispatch = (sender, line) -> {
            throw new IllegalStateException("명령 폭발");
        };
        start(service, List.of(service.consoleStep("a", true), service.consoleStep("b", true)));
        assertEquals(List.of("a"), dispatched);
        assertTrue(String.join("\n", shown).contains("명령 폭발"), shown.toString());
    }

    @Test
    void capturedOutputReachesTheExecutor() {
        var service = service(true);
        onDispatch = (sender, line) -> {
            assertInstanceOf(ConsoleCommandSender.class, sender, "콘솔 발신자로 부른다");
            sender.sendMessage("라이센스를 지급했습니다.");
            sender.sendMessage(Component.text("국고 ").append(Component.text("개설")));
            return true;
        };
        start(service, List.of(service.consoleStep("a", true)));
        var text = String.join("\n", shown);
        assertTrue(text.contains("라이센스를 지급했습니다.") && text.contains("국고 개설"), text);
    }

    @Test
    void theSameTargetCannotRunTwiceAtOnceButCanAgainAfterwards() {
        var service = service(false);
        assertTrue(service.start(executor, target, "Steve", "preset", "프리셋 p1",
                List.of(service.consoleStep("a", true)), request));
        assertFalse(service.start(executor, target, "Steve", "preset", "프리셋 p1",
                List.of(service.consoleStep("b", true)), request), "실행 중");
        host.runAll();
        assertEquals(List.of("a"), dispatched);
        assertTrue(start(service, List.of(service.consoleStep("c", true))), "끝난 뒤에는 다시 가능");
        assertEquals(List.of("a", "c"), dispatched);
    }

    @Test
    void theCapturingConsoleActsAsTheConsoleAndKeepsTheRealServer() {
        var lines = new ArrayList<String>();
        var console = CapturingConsole.create(server, lines::add);
        assertSame(server, console.getServer(), "Paper 명령이 getServer로 서버를 꺼낸다");
        assertTrue(console.hasPermission("anything"));
        assertEquals("CONSOLE", console.getName());
        console.sendMessage(new String[]{"한 줄", "두 줄"});
        console.sendMessage(Component.text("세 줄"));
        assertEquals(List.of("한 줄", "두 줄", "세 줄"), lines);
        assertEquals(AdminAction.Actor.console(), AdminAudit.actor(console), "운영 행위 기록의 실행자는 콘솔");
    }
}
