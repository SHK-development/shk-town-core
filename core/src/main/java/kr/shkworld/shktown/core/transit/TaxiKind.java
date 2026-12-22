package kr.shkworld.shktown.core.transit;

import java.util.Locale;
import java.util.Optional;

/** 택시 종류 (TRANSIT-REQ-087·088). 이용 조건, 요금, 내부 칸, 재사용 대기가 서로 독립이다. */
public enum TaxiKind {
    NORMAL, VIP;

    /** 화면 값과 문구 키에 쓰는 이름. */
    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** 명령에 적은 이름. "일반"도 받는다. */
    public static Optional<TaxiKind> of(String text) {
        var name = text == null ? "" : text.trim();
        return name.equals("일반") || name.equalsIgnoreCase("normal") ? Optional.of(NORMAL)
                : name.equalsIgnoreCase("vip") ? Optional.of(VIP) : Optional.empty();
    }
}
