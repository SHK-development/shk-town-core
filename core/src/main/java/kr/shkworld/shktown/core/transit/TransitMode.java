package kr.shkworld.shktown.core.transit;

import java.util.Locale;
import java.util.Optional;

/**
 * 교통 수단 (transit.md). 설정 파일의 섹션 이름이 {@link #key}다. {@link #BUILDING}은 타는 곳이 없는 택시 목적지(건물명)다
 * (TRANSIT-REQ-063).
 */
public enum TransitMode {
    BUS("bus"), TRAIN("train"), TAXI("taxi"), BUILDING("building");

    private final String key;

    TransitMode(String key) {
        this.key = key;
    }

    public String key() {
        return key;
    }

    /** 그곳에서 탈 수 있는가. 건물은 택시가 내려 주기만 한다. */
    public boolean boardable() {
        return this != BUILDING;
    }

    public static Optional<TransitMode> of(String text) {
        if (text == null) {
            return Optional.empty();
        }
        var lower = text.trim().toLowerCase(Locale.ROOT);
        for (var mode : values()) {
            if (mode.key.equals(lower)) {
                return Optional.of(mode);
            }
        }
        return Optional.empty();
    }
}
