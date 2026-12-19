package kr.shkworld.shktown.core.transit;

import java.util.Locale;
import java.util.Optional;

/** 교통 수단 (transit.md). 설정 파일의 섹션 이름이 {@link #key}다. */
public enum TransitMode {
    BUS("bus"), TRAIN("train"), TAXI("taxi");

    private final String key;

    TransitMode(String key) {
        this.key = key;
    }

    public String key() {
        return key;
    }

    /** 섬(월드) 사이를 이동할 수 있는 수단인가 (POL-104: 버스는 안 되고 기차·택시는 된다). */
    public boolean crossesWorlds() {
        return this != BUS;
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
