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
