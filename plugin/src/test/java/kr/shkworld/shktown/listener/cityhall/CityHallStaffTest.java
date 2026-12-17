package kr.shkworld.shktown.listener.cityhall;

import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 근무 공무원 판정 (CITYHALL AC-003, QA 2026-12-17 결함 A): 선언되지 않은 근무 노드는 Bukkit 기본값이 op 허용이므로
 * 노드가 명시적으로 켜진 사람만 센다. 공무직이 아닌 op가 공무원 수에 들어가면 전입 대기·심화와 이동권이 틀어진다.
 */
class CityHallStaffTest {
    private static final String NODE = "shktown.civil.cityhall.duty";

    /** isPermissionSet·hasPermission·isOp만 답하는 가짜 플레이어. Boolean 값은 null이면 설정 안 됨. */
    private static Player player(boolean op, Boolean node) {
        Map<String, Object> answers = Map.of(
                "isOp", op,
                "isPermissionSet", node != null,
                "hasPermission", node != null ? node : op); // 미설정 노드는 op 기본 허용 (Permission.DEFAULT_PERMISSION)
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> {
                    var answer = answers.get(method.getName());
                    if (answer == null) {
                        throw new UnsupportedOperationException(method.getName());
                    }
                    return answer;
                });
    }

    @Test
    void anOpWhoIsNotCivilStaffIsNotCounted() {
        assertFalse(CityHallHelp.<Player>staffOnDuty(NODE).test(player(true, null)));
    }

    @Test
    void onlyAnExplicitlyGrantedNodeCounts() {
        var onDuty = CityHallHelp.<Player>staffOnDuty(NODE);
        assertTrue(onDuty.test(player(false, true)), "근무 중인 공무원");
        assertFalse(onDuty.test(player(true, false)), "퇴근한 op 공무원 (세션이 false로 명시)");
        assertFalse(onDuty.test(player(false, null)), "일반 시민");
    }
}
