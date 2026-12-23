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

    /**
     * 좁은 칸(잔액 HUD)에 넣는 한국어 축약. 1만 미만은 쉼표 서식이고, 그 위는 만·억·조로 줄인다.
     * 100단위 미만일 때만 소수 한 자리를 보이며, 가진 돈보다 많아 보이지 않게 버린다.
     * 예: 9999 → "9,999", 12999 → "1.2만", 1234567 → "123만", 250000000 → "2.5억".
     */
    public static String compact(long amount) {
        if (amount > -10_000 && amount < 10_000) {
            return format(amount);
        }
        long unit = 10_000;
        String name = "만";
        if (amount >= 1_000_000_000_000L || amount <= -1_000_000_000_000L) {
            unit = 1_000_000_000_000L;
            name = "조";
        } else if (amount >= 100_000_000 || amount <= -100_000_000) {
            unit = 100_000_000;
            name = "억";
        }
        long whole = amount / unit;
        long tenth = Math.abs(amount % unit) / (unit / 10);
        boolean decimal = whole > -100 && whole < 100 && tenth > 0;
        return whole + (decimal ? "." + tenth : "") + name;
    }
}
