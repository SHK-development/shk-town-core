package kr.shkworld.shktown.core.workbench;

import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 플레이어마다 열려 있는 조리대 화면과 닫는 주체를 구분한다 (COOK-REQ-013). 닫힘 이벤트는 플레이어가 닫았을 때뿐 아니라 엔진이 화면을
 * 닫을 때도 오고 화면을 다시 열 때도 오므로, 투입물을 돌려주는 일이 두 번 일어나거나 새 화면의 투입물을 옛 화면의 닫힘이 돌려주지
 * 않게 한다. 메인 스레드에서만 쓴다.
 *
 * @param <T> 화면 한 번을 나타내는 객체 (같은 객체인지는 참조로 비교한다)
 */
public final class BenchScreens<T> {
    private final Map<UUID, T> current = new HashMap<>();
    /** 엔진이 닫도록 한 화면: 이어서 오는 닫힘 이벤트는 무시한다. */
    private final Set<T> closing = Collections.newSetFromMap(new IdentityHashMap<>());

    /** 새 화면을 연다. 같은 플레이어의 이전 화면은 더 이상 현재가 아니다. */
    public void opened(UUID player, T screen) {
        current.put(player, screen);
    }

    public Optional<T> current(UUID player) {
        return Optional.ofNullable(current.get(player));
    }

    /**
     * 플레이어가 화면을 닫았다 (닫힘 이벤트).
     *
     * @return 이 닫힘이 현재 화면을 닫은 것이면 true: 호출자가 세션을 한 번 끝낸다. 엔진이 닫은 화면의 닫힘, 이미 처리했거나
     *         교체된 옛 화면의 닫힘이면 false
     */
    public boolean closedByPlayer(UUID player, T screen) {
        if (closing.remove(screen)) {
            return false;
        }
        if (current.get(player) != screen) {
            return false;
        }
        current.remove(player);
        return true;
    }

    /**
     * 엔진이 세션을 닫으며 화면도 닫으려 한다.
     *
     * @return 닫을 현재 화면. 호출자는 화면을 닫기 직전에 {@link #willClose}를 부른다
     */
    public Optional<T> closedByEngine(UUID player) {
        return Optional.ofNullable(current.remove(player));
    }

    /** 곧 화면을 닫는다: 이어서 오는 닫힘 이벤트는 {@link #closedByPlayer}에서 무시한다. */
    public void willClose(T screen) {
        closing.add(screen);
    }

    /** 화면을 닫지 못했다 (이미 다른 화면이 열려 있다 등): 무시 표시를 거둔다. */
    public void closeSkipped(T screen) {
        closing.remove(screen);
    }
}
