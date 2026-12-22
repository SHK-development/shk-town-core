package kr.shkworld.shktown.core.transit;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** 플레이어끼리 마지막으로 싸운 시각 (TRANSIT-REQ-080). 때린 쪽과 맞은 쪽 모두 전투 상태가 된다. */
public final class CombatClock {
    private final Map<UUID, Long> last = new HashMap<>();

    public void fought(UUID attacker, UUID victim, long nowMillis) {
        last.put(attacker, nowMillis);
        last.put(victim, nowMillis);
    }

    /** 마지막 전투부터 {@code seconds}초가 지나지 않았는가. 지난 기록은 지운다. */
    public boolean fighting(UUID player, int seconds, long nowMillis) {
        var at = last.get(player);
        if (at == null) {
            return false;
        }
        if (nowMillis - at >= seconds * 1000L) {
            last.remove(player);
            return false;
        }
        return true;
    }
}
