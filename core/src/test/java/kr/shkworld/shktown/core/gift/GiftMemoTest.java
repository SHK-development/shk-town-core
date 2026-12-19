package kr.shkworld.shktown.core.gift;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GiftMemoTest {
    private static String[] args(String line) {
        return line.split(" ");
    }

    @Test
    void reasonStaysInternalWhenNoMemoIsGiven() {
        var parsed = GiftMemo.parse(args("give Steve shk:apple 3 민원 #12 보상"), 4);
        assertEquals("민원 #12 보상", parsed.reason());
        assertNull(parsed.memo());
        assertEquals("운영진 지급", parsed.shown("운영진 지급")); // 사유가 선물함에 보이지 않는다
    }

    @Test
    void memoAfterTheSeparatorIsShownToThePlayer() {
        var parsed = GiftMemo.parse(args("give all shk:apple 3 7일 알파 참가 -- 알파 참가 감사 선물"), 5);
        assertEquals("알파 참가", parsed.reason());
        assertEquals("알파 참가 감사 선물", parsed.memo());
        assertEquals("알파 참가 감사 선물", parsed.shown("운영진 지급"));
    }

    @Test
    void onlyTheFirstSeparatorSplits() {
        var parsed = GiftMemo.parse(args("give Steve shk:apple 1 보상 -- 오류 -- 죄송합니다"), 4);
        assertEquals("보상", parsed.reason());
        assertEquals("오류 -- 죄송합니다", parsed.memo());
    }

    @Test
    void emptyPartsAreReportedAsEmpty() {
        var noReason = GiftMemo.parse(args("give Steve shk:apple 1 -- 선물"), 4);
        assertEquals("", noReason.reason()); // 사유 필수는 AdminAudit이 확인한다
        assertEquals("선물", noReason.memo());
        var noMemo = GiftMemo.parse(args("give Steve shk:apple 1 보상 --"), 4);
        assertEquals("보상", noMemo.reason());
        assertNull(noMemo.memo());
    }

    @Test
    void memoLongerThanTheColumnIsRejected() {
        assertFalse(new GiftMemo("r", "가".repeat(GiftMemo.MAX_LENGTH)).memoTooLong());
        assertTrue(new GiftMemo("r", "가".repeat(GiftMemo.MAX_LENGTH + 1)).memoTooLong());
        assertTrue(new GiftMemo("r", "😀".repeat(51)).memoTooLong()); // UTF-16 102자
    }
}
