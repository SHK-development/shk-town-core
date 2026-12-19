package kr.shkworld.shktown.core.common;

/**
 * 전체 점검 모드를 켜고 끄는 외부 플러그인(Maintenance)의 좁은 창구 (operations.md 8.1).
 * 점검 켜기·추방·접속 차단·시간 안내 방송은 그 플러그인이 맡고, 여기서는 시작 예약·취소·상태만 쓴다.
 * 모든 메서드는 메인 스레드에서 부른다.
 */
public interface MaintenanceSwitch {
    /** {@code minutes}분 뒤 점검 모드가 켜지도록 예약한다. 남은 시간 방송은 플러그인이 한다. */
    void startTimer(int minutes);

    /** 예약을 취소한다. */
    void abortTimer();

    /** 시작 예약이 진행 중인가. */
    boolean timerRunning();

    /** 점검 모드가 켜져 있는가. */
    boolean active();

    /** 점검 모드를 끈다. */
    void deactivate();
}
