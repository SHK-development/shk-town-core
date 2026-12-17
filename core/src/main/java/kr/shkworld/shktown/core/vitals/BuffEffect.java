package kr.shkworld.shktown.core.vitals;

/**
 * 버프가 바꾸는 판정 (요리 명세 COOK-REQ-040~044). 각 콘텐츠는 판정하는 순간 {@link BuffLookup#total}로 켜진 값의 합을 읽는다.
 * 값의 단위: EXTRA_·SUCCESS_·PROTECT_는 확률 %p(3.5 = 3.5%p), WORKTIME_·FISH_WAIT는 줄이는 비율 %(3 = 3%), SPEED는 이동속도
 * 속성에 더하는 값(0.001).
 */
public enum BuffEffect {
    /** 벌목·채광·낚시·농사·도축 기본 산출물 1개 추가 (COOK-REQ-040) */
    EXTRA_WOOD, EXTRA_MINE, EXTRA_FISH, EXTRA_FARM, EXTRA_SLAUGHTER,
    /** 벌목·채광 작업 시간, 낚시 미니게임 등장 대기 시간 단축 (COOK-REQ-041) */
    WORKTIME_WOOD, WORKTIME_MINE, FISH_WAIT,
    /** 제작·가공·제련 성공률 (COOK-REQ-042) */
    SUCCESS_CRAFT, SUCCESS_PROCESS, SUCCESS_SMELT,
    /** 제작·가공·제련 낱개 파괴 확률 차감, 하한 0% (COOK-REQ-042) */
    PROTECT_CRAFT, PROTECT_PROCESS, PROTECT_SMELT,
    /** 이동속도 (COOK-REQ-043) */
    SPEED,
    /** 절도 성공 시 보상 1개 추가 (COOK-REQ-043) */
    EXTRA_THEFT,
    /** 완성 음식 성공 회차마다 같은 음식 1개 추가 (COOK-REQ-044) */
    EXTRA_COOKING
}
