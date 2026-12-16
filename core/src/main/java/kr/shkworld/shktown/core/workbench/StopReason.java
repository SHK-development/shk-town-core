package kr.shkworld.shktown.core.workbench;

/** 생산이 멈춘 이유. UI는 이 값으로 안내 문구를 고른다 (messages.yml workbench.stop.<소문자>). */
public enum StopReason {
    /** 플레이어가 중단 버튼·명령으로 멈춤 */
    STOPPED,
    /** 화면을 닫음·작업대를 떠남 */
    CLOSED,
    NO_MATERIALS,
    NO_SPACE,
    NO_MONEY,
    NO_TOOL,
    /** 라이선스 해제·등급 부족 */
    NO_LICENSE,
    MOVED_AWAY,
    /** 1회만 하는 설정(repeat: false)에서 한 번을 마쳤다 */
    COMPLETED,
    /** 작업 중 피격 (재활용 기획서 마: 작업 중 피격되면 작업을 취소한다). 작업대 설정 cancel-on-damage */
    DAMAGED,
    QUIT,
    SHUTDOWN,
    ERROR
}
