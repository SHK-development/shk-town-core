package kr.shkworld.shktown.service.workbench;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** 작업대 Glyphwork 화면 값의 이름과 빈 줄 규칙 (메뉴 파일이 이 이름을 쓴다). */
class WorkbenchBoardTest {
    private final WorkbenchBoard board = new WorkbenchBoard("craftable", 2, 3, 13,
            List.of(new WorkbenchBoard.Row("axe_e", "logging_axe_e", "E급 도끼", WorkbenchBoard.Status.OK, "제작 가능", true),
                    new WorkbenchBoard.Row("axe_d", "logging_axe_d", "D급 도끼", WorkbenchBoard.Status.LOCKED, "필요 등급 준2급", false)),
            List.of(new WorkbenchBoard.Input("smelting_copper_ingot", "구리 주괴", 3, 38),
                    new WorkbenchBoard.Input("crafting_hammer_e", "E급 망치", 1, 0)),
            List.of(new WorkbenchBoard.Reward("scrap_metal", "고철", "0-3", ""), new WorkbenchBoard.Reward("plastic", "플라스틱", "1", "")),
            Map.of("fee", "100", "protect", "off"));

    @Test
    void readsListRowsAndPaging() {
        assertEquals("axe_e", board.value("list_1_id"));
        assertEquals("logging_axe_e", board.value("list_1_icon"));
        assertEquals("ok", board.value("list_1_status"));
        assertEquals("yes", board.value("list_1_favorite"));
        assertEquals("locked", board.value("list_2_status"));
        assertEquals("필요 등급 준2급", board.value("list_2_note"));
        assertEquals("no", board.value("list_2_favorite"));
        assertEquals("craftable", board.value("filter"));
        assertEquals("2", board.value("page"));
        assertEquals("3", board.value("pages"));
        assertEquals("13", board.value("list_count"));
    }

    @Test
    void readsInputsWithHammer() {
        assertEquals("2", board.value("input_count"));
        assertEquals("38", board.value("input_1_owned"));
        assertEquals("yes", board.value("input_1_enough"));
        assertEquals("crafting_hammer_e", board.value("input_2_icon"));
        assertEquals("no", board.value("input_2_enough"));
    }

    @Test
    void readsRewardsAndHidesTheirRate() {
        assertEquals("2", board.value("reward_count"));
        assertEquals("고철", board.value("reward_1_name"));
        assertEquals("0-3", board.value("reward_1_count"));
        assertEquals("", board.value("reward_1_rate"));
        assertEquals("plastic", board.value("reward_2_icon"));
        assertEquals("", board.value("reward_3_name"));
    }

    @Test
    void lackingCountsOnlyWhatIsMissing() {
        assertEquals(0, new WorkbenchBoard.Input("a", "구리 주괴", 3, 38).lacking());
        assertEquals(1, new WorkbenchBoard.Input("a", "구리 주괴", 3, 2).lacking());
    }

    @Test
    void rateDropsDecimalsAndWholeSecondsHaveNone() {
        assertEquals("60", WorkbenchBoard.percent(60));
        assertEquals("61", WorkbenchBoard.percent(61.9));
        assertEquals("58", WorkbenchBoard.percent(0.58 * 100));
        assertEquals("5", WorkbenchBoard.seconds(5));
        assertEquals("4.5", WorkbenchBoard.seconds(4.5));
        assertEquals("0", WorkbenchBoard.progress(0));
        assertEquals("33.3", WorkbenchBoard.progress(1 / 3.0));
        assertEquals("99.9", WorkbenchBoard.progress(0.9999));
        assertEquals("100", WorkbenchBoard.progress(1));
    }

    @Test
    void unusedLinesAreEmptyAndUnknownKeysAreLeftToOthers() {
        assertEquals("", board.value("list_3_id"));
        assertEquals("", board.value("input_3_icon"));
        assertEquals("100", board.value("fee"));
        assertNull(board.value("progress"));
        assertNull(board.value("input_1_material"));
    }

    @Test
    void iconIsTheItemIdWithoutNamespace() {
        assertEquals("logging_axe_e", WorkbenchBoard.icon("shktown:logging_axe_e"));
        assertEquals("stone", WorkbenchBoard.icon("stone"));
    }
}
