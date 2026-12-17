package kr.shkworld.shktown.core.repair;

/** 수리 한 번의 결과 (repair.md 1.4, 1.6). */
public enum RepairOutcome {
    /** 최대 내구도까지 회복, 누적 성공 +1 */
    SUCCESS,
    /** 실패했지만 보존: 수리비만 낸다 */
    PRESERVED,
    /** 실패 후 파괴: 장비가 사라진다 */
    DESTROYED,
    /** 파괴 판정이 났지만 보호권 1장으로 막았다: 장비와 누적 성공 유지 */
    PROTECTED
}
