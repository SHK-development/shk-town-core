package kr.shkworld.shktown.core.storage;

import java.util.Locale;
import java.util.Optional;

/** 창고지기 배치 장소 (편의시설 기획서 "창고지기"). 창고와 확장 상태는 장소·플레이어별로 독립이다. */
public enum StorageSite {
    PLAZA("광장"),
    LOGGING("벌목장"),
    MINE("광산"),
    GATHERING("채집장"),
    FARM("농장"),
    SLAUGHTER("도축장"),
    FISHING("민물낚시장");

    private final String displayName;

    StorageSite(String displayName) {
        this.displayName = displayName;
    }

    /** DB·명령에 쓰는 ID. 바꾸면 저장된 창고를 잃는다. */
    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    public String displayName() {
        return displayName;
    }

    /** ID 또는 한글 장소명. */
    public static Optional<StorageSite> parse(String text) {
        for (var site : values()) {
            if (site.id().equalsIgnoreCase(text) || site.displayName.equals(text)) {
                return Optional.of(site);
            }
        }
        return Optional.empty();
    }
}
