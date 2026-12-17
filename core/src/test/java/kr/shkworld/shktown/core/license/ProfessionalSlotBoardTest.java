package kr.shkworld.shktown.core.license;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** 수첩 전문 탭 장비창 값 (LICENSE-REQ-033). */
class ProfessionalSlotBoardTest {
    private static final Map<String, Integer> SIZES = Map.of("woodworking", 1, "recycling", 2);

    private static ProfessionalSlotBoard board(List<String> equipped, int open, long nextCost) {
        return ProfessionalSlotBoard.of(equipped, id -> SIZES.getOrDefault(id, 1), open, 9, nextCost);
    }

    @Test
    void multiSlotLicenseFillsConsecutiveSlotsAndMarksOnlyTheFirstAsHead() {
        var board = board(List.of("recycling", "woodworking"), 4, 1500);

        assertEquals("recycling", board.value("slot_1"));
        assertEquals("recycling", board.value("slot_2"));
        assertEquals("true", board.value("slot_1_head"));
        assertEquals("false", board.value("slot_2_head"));
        assertEquals("woodworking", board.value("slot_3"));
        assertEquals("true", board.value("slot_3_head"));
        assertEquals("empty", board.value("slot_4"));
        assertEquals("locked", board.value("slot_5"));
        assertEquals("locked", board.value("slot_9"));
        assertEquals("3", board.value("used"));
        assertEquals("4", board.value("open"));
        assertEquals("9", board.value("max"));
        assertEquals("1500", board.value("next_cost"));
    }

    @Test
    void maxedBoardHasEmptyNextCostAndUnknownKeysAreNull() {
        var board = board(List.of(), 9, -1);

        assertEquals("", board.value("next_cost"));
        assertEquals("empty", board.value("slot_9"));
        assertNull(board.value("slot_10"));
        assertNull(board.value("slot_x"));
        assertNull(board.value("other"));
    }
}
