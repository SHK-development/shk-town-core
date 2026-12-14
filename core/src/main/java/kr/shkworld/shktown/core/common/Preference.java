package kr.shkworld.shktown.core.common;

import java.util.Arrays;
import java.util.Optional;

/**
 * 플레이어 개인 설정 중 켜짐/꺼짐 항목 (저장은 {@code player_settings}의 키-값). 값이 없으면 {@link #defaultOn}이 기본이다.
 * Bukkit에 의존하지 않는 규칙만 둔다. 미성숙 작물 보호({@code farming.protect-unripe})와 글꼴({@code ui.font})은 각 모듈이 따로 저장한다.
 */
public enum Preference {
    /** HUD 표시 (직업 경험치 팝업 등 Core가 띄우는 HUD, BetterHud 상시 HUD는 훅으로 연결) */
    HUD("ui.hud", "hud", true),
    /** 배경음악 */
    BGM("audio.bgm", "bgm", true),
    /** 효과음 (Core가 재생하는 작업·완료 소리) */
    SFX("audio.sfx", "sfx", true),
    /** 상호작용 힌트 (바라보면 뜨는 안내 문구·이미지). 오류·결과 메시지는 해당하지 않는다 */
    HINTS("ui.hints", "hints", true);

    private final String key;
    private final String placeholder;
    private final boolean defaultOn;

    Preference(String key, String placeholder, boolean defaultOn) {
        this.key = key;
        this.placeholder = placeholder;
        this.defaultOn = defaultOn;
    }

    /** {@code player_settings.setting_key} */
    public String key() {
        return key;
    }

    /** {@code %shktown_setting_<이름>%}의 이름 */
    public String placeholder() {
        return placeholder;
    }

    public boolean defaultOn() {
        return defaultOn;
    }

    /** 저장된 문자열을 해석한다. 없거나 모르는 값이면 기본값 (정확히 {@code "false"}만 꺼짐으로 읽던 기존 규칙과 같다). */
    public boolean parse(String stored) {
        if ("true".equals(stored)) {
            return true;
        }
        if ("false".equals(stored)) {
            return false;
        }
        return defaultOn;
    }

    public static Optional<Preference> byPlaceholder(String name) {
        return Arrays.stream(values()).filter(p -> p.placeholder.equals(name)).findFirst();
    }
}
