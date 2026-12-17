package kr.shkworld.shktown.persistence.living;

import kr.shkworld.shktown.core.license.LicenseType;

import java.util.Arrays;
import java.util.Optional;

/**
 * 생활 도감 기록의 콘텐츠 종류. {@link #key()}는 DB의 {@code content} 열과 폰 값 {@code %shktown_dex_<key>_*%}에 그대로 쓰므로
 * 한번 정하면 바꾸지 않는다. 생활 직업 콘텐츠의 키는 라이센스 ID와 같다. 새 콘텐츠는 여기에 한 줄 추가하면 된다.
 */
public enum DexContent {
    FISHING("fishing"),
    WOODCUTTING("woodcutting"),
    MINING("mining"),
    FARMING("farming"),
    SKINNING("skinning"),
    /** 요리 작업대 조리 결과 (요리 섭취는 기록하지 않는다: alpha-data.md의 {@code eat} 이벤트가 맡는다) */
    COOKING("cooking");

    private final String key;

    DexContent(String key) {
        this.key = key;
    }

    public String key() {
        return key;
    }

    public static Optional<DexContent> byKey(String key) {
        return Arrays.stream(values()).filter(content -> content.key.equals(key)).findFirst();
    }

    /** 라이센스에 대응하는 콘텐츠 (생활 직업과 요리). 대응이 없으면 비어 있다. */
    public static Optional<DexContent> of(LicenseType license) {
        return byKey(license.getId());
    }
}
