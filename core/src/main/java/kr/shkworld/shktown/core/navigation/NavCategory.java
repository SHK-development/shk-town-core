package kr.shkworld.shktown.core.navigation;

import java.util.Locale;
import java.util.Optional;

/** 내비 목적지 분류 (navigation.md NAV-REQ-001). 설정·명령·상태 값에는 소문자 ID를 쓴다. */
public enum NavCategory {
    TAXI, BUS, TRAIN, DELIVERY, SHOP, PUBLIC, STORAGE, PARTTIME, BUILDING;

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static Optional<NavCategory> parse(String text) {
        for (var category : values()) {
            if (category.id().equalsIgnoreCase(text)) {
                return Optional.of(category);
            }
        }
        return Optional.empty();
    }
}
