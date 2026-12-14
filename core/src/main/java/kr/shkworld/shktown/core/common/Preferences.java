package kr.shkworld.shktown.core.common;

import java.util.UUID;

/**
 * 플레이어 개인 설정을 읽는 창구. 구현은 메모리 캐시만 읽어야 한다 (메인 스레드·비동기 어디서든 호출한다).
 * 설정을 쓰지 않는 곳(테스트, 설정 기능이 꺼진 서버)은 {@link #DEFAULTS}를 쓴다.
 */
@FunctionalInterface
public interface Preferences {
    /** 항상 각 항목의 기본값 (저장값 없음). */
    Preferences DEFAULTS = (player, preference) -> preference.defaultOn();

    boolean enabled(UUID player, Preference preference);
}
