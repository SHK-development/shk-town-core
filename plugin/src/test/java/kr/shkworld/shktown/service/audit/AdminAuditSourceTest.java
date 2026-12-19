package kr.shkworld.shktown.service.audit;

import kr.shkworld.shktown.core.audit.AdminAction;
import kr.shkworld.shktown.core.audit.AdminReasons;
import org.bukkit.command.ConsoleCommandSender;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** GM 화면이 부른 관리 명령은 경로 gui로, 직접 입력한 명령은 command로 기록된다. 범위를 벗어나면 되돌아간다. */
class AdminAuditSourceTest {
    private final AdminAudit audit = new AdminAudit(null, null, new AdminReasons(Map.of()), null);
    private final ConsoleCommandSender console = (ConsoleCommandSender) Proxy.newProxyInstance(
            ConsoleCommandSender.class.getClassLoader(), new Class<?>[]{ConsoleCommandSender.class},
            (proxy, method, args) -> {
                throw new UnsupportedOperationException(method.getName());
            });
    private final String[] args = {"reward", "Steve", "100", "admin", "이벤트", "보상"};

    private String source() {
        return audit.request(console, "bank.reward", args, 4).source();
    }

    @Test
    void guiScopeMarksOnlyTheWrappedCall() {
        assertEquals(AdminAction.COMMAND, source());
        var inside = new String[1];
        assertEquals(true, AdminAudit.fromGui(() -> {
            inside[0] = source();
            return true;
        }));
        assertEquals(AdminAction.GUI, inside[0]);
        assertEquals(AdminAction.COMMAND, source());
    }

    @Test
    void scopeEndsEvenWhenTheCommandThrows() {
        assertThrows(IllegalStateException.class, () -> AdminAudit.fromGui(() -> {
            throw new IllegalStateException("명령 실패");
        }));
        assertEquals(AdminAction.COMMAND, source());
    }
}
