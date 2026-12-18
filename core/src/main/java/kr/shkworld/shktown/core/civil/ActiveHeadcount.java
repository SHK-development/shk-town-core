package kr.shkworld.shktown.core.civil;

/**
 * 기관의 "활동 인원" 규칙: 접속 중이고 AFK가 아닌 근무자(기관장 포함)와 접속 종료 유예 중인 출근자를 센다.
 * 유예 중인 출근자는 AFK 여부와 무관하게 센다. 의료청 활동 구급대원과 경찰 시스템 범죄 인원(CIVIL-REQ-029, POL-097)이 쓴다.
 */
public final class ActiveHeadcount {
    private ActiveHeadcount() {}

    /** 이 근무자를 활동 인원에 넣는가. {@code graced}면 접속 종료 유예 중이다. */
    public static boolean counts(boolean working, boolean afk, boolean graced) {
        return graced || (working && !afk);
    }
}
