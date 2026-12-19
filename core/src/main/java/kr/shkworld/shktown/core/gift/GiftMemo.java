package kr.shkworld.shktown.core.gift;

import kr.shkworld.shktown.core.audit.AdminReason;

/**
 * {@code /shkgift give}의 사유와 선물 메모 (operations.md 8.2, PM 2026-12-19).
 * 사유는 관리 기록에만 남고 받는 사람에게는 보이지 않는다. 받는 사람에게 보일 메모는 {@code -- } 뒤에 따로 쓴다:
 * {@code … <사유...> -- <메모...>}. 메모를 생략하면 고정 문구를 보인다.
 *
 * @param reason 관리 기록 사유 ({@code --} 앞, 정리된 값. 비었을 수 있다: 확인은 {@link AdminReason#problem})
 * @param memo   받는 사람에게 보일 메모. 생략했으면 null
 */
public record GiftMemo(String reason, String memo) {
    /** gift_boxes.memo 열 길이 (UTF-16 단위). */
    public static final int MAX_LENGTH = 100;
    public static final String SEPARATOR = "--";

    /** {@code args[from]}부터 읽는다. 처음 나온 {@code --}만 구분자다 (메모 안의 {@code --}는 그대로 둔다). */
    public static GiftMemo parse(String[] args, int from) {
        int separator = -1;
        for (int i = Math.max(from, 0); i < args.length; i++) {
            if (args[i].equals(SEPARATOR)) {
                separator = i;
                break;
            }
        }
        if (separator < 0) {
            return new GiftMemo(AdminReason.join(args, from), null);
        }
        var reason = AdminReason.join(java.util.Arrays.copyOfRange(args, 0, separator), from);
        var memo = AdminReason.join(args, separator + 1);
        return new GiftMemo(reason, memo.isEmpty() ? null : memo);
    }

    /** 메모가 열 길이를 넘는가 (자르지 않고 다시 쓰게 한다). */
    public boolean memoTooLong() {
        return memo != null && memo.length() > MAX_LENGTH;
    }

    /** 선물함에 보일 메모: 쓴 메모, 없으면 고정 문구. 사유는 보이지 않는다. */
    public String shown(String fallback) {
        return memo != null ? memo : fallback;
    }
}
