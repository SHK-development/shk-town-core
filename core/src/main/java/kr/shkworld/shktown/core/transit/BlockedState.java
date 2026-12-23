package kr.shkworld.shktown.core.transit;

import java.util.Locale;
import java.util.Optional;

/**
 * 이용할 수 없는 플레이어 상태 (TRANSIT-REQ-006). 어떤 상태를 막을지는 {@code transit.yml blocked-states}로 정한다
 * (범죄자 등은 그 상태를 기록하는 기능이 생기면 더한다). {@link #key}가 설정 값이다.
 */
public enum BlockedState {
    FAINTED("fainted"), SLAUGHTER_SESSION("slaughter-session"),
    /** 다른 플레이어와 싸운 지 얼마 되지 않았다 ({@link CombatClock}). */
    COMBAT("combat"),
    /** 경찰 도구에 맞았거나 체포돼 움직일 수 없다. */
    RESTRAINED("restrained");

    private final String key;

    BlockedState(String key) {
        this.key = key;
    }

    /** 타고 있는 동안 이 상태가 되면 내려야 하는가. 전투 상태와 묶인 상태는 신청할 때만 본다. */
    public boolean endsRide() {
        return this != COMBAT && this != RESTRAINED;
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
