package kr.shkworld.shktown.core.vitals;

/**
 * 배고픔을 쓰고, 배고픔이 0이면 막히는 생활 작업 (POLICIES-POL-089 "채집·조리 등"). 설정 파일 키는 소문자 이름이다.
 * 조리는 요리 개편(OPEN-025)이 들어올 때 추가한다.
 */
public enum Work {
    /** 벌목 노드 채집 (한 번 캐기). */
    WOODCUTTING,
    /** 채광 노드 채집 (한 번 캐기). */
    MINING,
    /** 낚시 (던지기로 시작, 낚아 올리면 완료). */
    FISHING,
    /** 농사 (심기·수확). */
    FARMING,
    /** 도축 (공격으로 시작, 처치하면 완료). */
    SLAUGHTER;

    public String key() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }
}
