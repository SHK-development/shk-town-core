package kr.shkworld.shktown.core.common;

import java.util.Locale;

/**
 * 화면에 보이는 금액의 천 단위 쉼표 서식. 메시지 자리표시자에 금액을 넘길 때 쓴다.
 * 수량·연도·ID 같은 다른 숫자에는 쓰지 않는다. 서버 언어 설정과 관계없이 항상 쉼표를 쓴다.
 */
public final class Won {
    private Won() {
    }

    /** 예: 90000 → "90,000", -90000 → "-90,000". */
    public static String format(long amount) {
        return String.format(Locale.ROOT, "%,d", amount);
    }
}
