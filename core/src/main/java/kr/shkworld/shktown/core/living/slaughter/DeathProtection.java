package kr.shkworld.shktown.core.living.slaughter;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * 도축장 사망 직후의 보호 대상 (SLAUGHTER-DEC-010). 같은 틱에 사망 이벤트가 연달아 오면 첫 이벤트가 세션을 끝내므로,
 * 두 번째 이벤트는 세션만으로는 보호할 수 없다. 사망 처리 때 표시하고 부활·퇴장 때 지운다. 메인 스레드에서만 쓴다.
 */
public final class DeathProtection {
    private final Set<UUID> dead = new HashSet<>();

    public void mark(UUID player) {
        dead.add(player);
    }

    public boolean protects(UUID player) {
        return dead.contains(player);
    }

    public void clear(UUID player) {
        dead.remove(player);
    }
}
