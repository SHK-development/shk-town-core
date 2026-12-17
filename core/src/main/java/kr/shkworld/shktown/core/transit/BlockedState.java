package kr.shkworld.shktown.core.transit;

import java.util.Locale;
import java.util.Optional;

/**
 * 이용할 수 없는 플레이어 상태 (TRANSIT-REQ-006). 어떤 상태를 막을지는 {@code transit.yml blocked-states}로 정한다
 * (전투·경찰 기획 확정 뒤 수감 등을 더한다). {@link #key}가 설정 값이다.
 */
public enum BlockedState {
    FAINTED("fainted"), SLAUGHTER_SESSION("slaughter-session");

    private final String key;

    BlockedState(String key) {
        this.key = key;
    }

    public String key() {
        return key;
    }

    public static Optional<BlockedState> of(String text) {
        if (text == null) {
            return Optional.empty();
        }
        var lower = text.trim().toLowerCase(Locale.ROOT);
        for (var state : values()) {
            if (state.key.equals(lower)) {
                return Optional.of(state);
            }
        }
        return Optional.empty();
    }
}
