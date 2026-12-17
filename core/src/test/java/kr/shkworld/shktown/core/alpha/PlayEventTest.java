package kr.shkworld.shktown.core.alpha;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 플레이 이벤트의 입력 정리 (ADATA-REQ-002). */
class PlayEventTest {
    private static PlayEvent event(String kind, String detail) {
        return new PlayEvent(1, UUID.randomUUID(), kind, detail, "world", 1, 2, 3);
    }

    @Test
    void kindMustBeAShortLowercaseCode() {
        assertEquals("gui_open", event("gui_open", null).kind());
        for (var bad : new String[] {"", "GUI", "gui open", "한글", "a".repeat(PlayEvent.MAX_KIND + 1)}) {
            assertThrows(IllegalArgumentException.class, () -> event(bad, null), bad);
        }
        assertThrows(IllegalArgumentException.class, () -> event(null, null));
    }

    @Test
    void blankDetailBecomesNull() {
        assertNull(event("command", null).detail());
        assertNull(event("command", "   ").detail());
        assertEquals("벌목", event("command", " 벌목 ").detail());
    }

    @Test
    void longDetailIsTruncatedToTheColumnLength() {
        assertEquals(PlayEvent.MAX_DETAIL, event("command", "x".repeat(500)).detail().length());
    }

    @Test
    void truncationDoesNotSplitASurrogatePair() {
        var emoji = "😀"; // UTF-16 두 칸
        var cut = event("command", "x".repeat(PlayEvent.MAX_DETAIL - 1) + emoji).detail();
        assertEquals("x".repeat(PlayEvent.MAX_DETAIL - 1), cut, "깨진 글자 대신 통째로 버린다");
    }
}
