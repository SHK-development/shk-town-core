package kr.shkworld.shktown.service.alpha;

import kr.shkworld.shktown.core.alpha.ConfigVersion;

/**
 * 설정 스냅샷 기록 창구 (POL-110 D, alpha-data.md): 기동·재적용 때 설정 파일의 버전을 남겨, 이벤트를 "그 시점의 설정"으로
 * 해석하게 한다. 메인 스레드에서 부르고, 실패해도 호출자에게 예외를 던지지 않는다.
 */
public interface ConfigSnapshots {
    /** 기록하지 않는다 (alpha-data가 꺼졌거나 DB가 없을 때). */
    ConfigSnapshots NONE = (cause, version) -> { };

    /** @param cause 계기 ({@code boot}·{@code reload}) */
    void record(String cause, ConfigVersion version);
}
