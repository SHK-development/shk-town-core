package kr.shkworld.shktown.core.notice;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class NoticeTest {
    @Test
    void keepsFileOrderAndSkipsBadEntries() {
        var loaded = Notice.parse(List.of(
                Map.of("id", "b", "title", "둘째", "date", "2026-12-18", "body", "본문"),
                Map.of("id", "a", "title", "첫째"),
                Map.of("id", "a", "title", "중복"),
                Map.of("id", "공지", "title", "한글 id"),
                Map.of("id", "c"),
                Map.of("id", "d", "title", "날짜 값", "date", java.util.Date.from(java.time.Instant.parse("2026-12-20T00:00:00Z")))));

        assertEquals(List.of(new Notice("b", "둘째", "2026-12-18", "본문"), new Notice("a", "첫째", "", ""),
                new Notice("d", "날짜 값", "2026-12-20", "")), loaded.notices());
        assertEquals(3, loaded.warnings().size());
    }
}
