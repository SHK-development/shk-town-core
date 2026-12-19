package kr.shkworld.shktown.core.civil;

/**
 * 공무직 근무 시간(급여·근속 기준)이 쌓이는 조건. 출근 중이어도 AFK이거나 흉조 상태(POL-108, 절도 기획서 §3.카)이면 멈추고,
 * 풀리면 다시 쌓인다. 접속 종료 중에는 세지 않는다(부르는 쪽이 접속자만 본다). 추가근무 시간도 같은 근무 시간에서 나온다.
 */
public final class WorkClock {
    private WorkClock() {}

    public static boolean accrues(boolean working, boolean afk, boolean omen) {
        return working && !afk && !omen;
    }
}
