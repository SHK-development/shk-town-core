package kr.shkworld.shktown.service.audit;

import kr.shkworld.shktown.core.audit.AdminAction;
import kr.shkworld.shktown.core.audit.AdminReasons;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * GM 화면이 부른 관리 명령은 경로 gui로, 직접 입력한 명령은 command로 기록된다 (QA 4b 결함 A).
 * 서버는 명령 안에서 부른 명령을 나중에 실행하므로 호출 스택이 아니라 GM 표시로 구분한다. 표시는 다른 명령에 새지 않는다.
 */
class AdminAuditSourceTest {
    private final AdminAudit audit = new AdminAudit(null, null, new AdminReasons(Map.of()), null);
    private final String[] args = {"reward", "Steve", "100", "admin", "이벤트", "보상"};
    private final UUID gmId = UUID.randomUUID();
    private final Player gm = player(gmId);
    private final Player otherGm = player(UUID.randomUUID());
    private final ConsoleCommandSender console = (ConsoleCommandSender) Proxy.newProxyInstance(
            ConsoleCommandSender.class.getClassLoader(), new Class<?>[]{ConsoleCommandSender.class},
            (proxy, method, a) -> {
                throw new UnsupportedOperationException(method.getName());
            });

    private static Player player(UUID id) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, a) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getName" -> "GM";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private String source(CommandSender sender) {
        return audit.request(sender, "bank.reward", args, 4).source();
    }

    @Test
    void onlyTheWrappedGmsReasonCheckIsGuiAndOnlyOnce() {
        assertEquals(AdminAction.COMMAND, source(gm));
        var inside = new String[4];
        assertTrue(audit.asGui(gmId, () -> {
            inside[0] = source(otherGm); // 다른 GM이 같은 틱에 직접 입력한 명령
            inside[1] = source(console);
            inside[2] = source(gm);
            inside[3] = source(gm); // 화면이 부른 명령 하나가 사유를 두 번 확인하지는 않지만, 두 번째는 화면 경로가 아니다
            return true;
        }));
        assertEquals(List.of(AdminAction.COMMAND, AdminAction.COMMAND, AdminAction.GUI, AdminAction.COMMAND),
                List.of(inside));
        assertEquals(AdminAction.COMMAND, source(gm));
    }

    @Test
    void unusedMarkEndsWithTheCall() {
        // 화면이 부른 명령이 사유를 확인하지 않고 끝났다 (사용법 안내 등): 다음 직접 입력이 gui로 남지 않는다
        assertFalse(audit.asGui(gmId, () -> false));
        assertEquals(AdminAction.COMMAND, source(gm));
        assertThrows(IllegalStateException.class, () -> audit.asGui(gmId, () -> {
            throw new IllegalStateException("명령 실패");
        }));
        assertEquals(AdminAction.COMMAND, source(gm));
    }
}
