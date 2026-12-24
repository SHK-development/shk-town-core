package kr.shkworld.shktown.integration.glyphwork;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 메뉴 파일에서 안내 칸을 읽는다. 칸이 없거나 넘치는 안내는 채팅으로 가야 하므로 false여야 한다. */
class NoticeAreasTest {
    @Test
    void readsTheLargestNoticeAreaOfAMenu() {
        var area = NoticeAreas.parse("""
                - {"text": "%shktown_msg_wide_2_1%"}
                - {"text": "%shktown_msg_wide_2_2%"}
                """);
        assertEquals(new NoticeAreas.Area(true, 2), area);
        assertTrue(area.fits("보호권이 없습니다. 미사용으로 바꾸면 가공할 수 있습니다."));
        assertFalse(area.fits("가".repeat(41)));
        assertEquals(new NoticeAreas.Area(false, 6),
                NoticeAreas.parse("%shktown_msg_phone_1_1% %shktown_msg_phone_6_2% %shktown_msg_phone_3_1%"));
    }

    @Test
    void aMenuWithoutANoticeAreaShowsNothing() {
        var area = NoticeAreas.parse("- {\"text\": \"%shktown_balance%\"}");
        assertEquals(NoticeAreas.Area.NONE, area);
        assertFalse(area.fits("짧은 안내"));
    }
}
