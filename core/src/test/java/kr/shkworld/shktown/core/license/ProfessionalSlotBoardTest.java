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
        assertEquals("1,500", board.value("next_cost"));
    }

    @Test
    void grandfatheredOverCapacityIsDrawnWithoutError() {
        // 목적: 요리 점유가 1 → 2칸으로 늘어 기존 장착(요리+재활용+목공 = 2+2+1)이 열린 3칸을 넘는 경우(PM 14회차: 장착 유지).
        // 예외 없이 앞에서부터 그리고, 넘친 칸은 잠긴 칸 자리에 라이센스로 보인다. 쓴 칸은 실제 합계(5)를 보여 준다.
        var board = ProfessionalSlotBoard.of(List.of("cooking", "recycling", "woodworking"),
                id -> Map.of("cooking", 2, "recycling", 2).getOrDefault(id, 1), 3, 9, 1500);

        assertEquals("5", board.value("used"));
        assertEquals("3", board.value("open"));
        assertEquals("recycling", board.value("slot_3"));
        assertEquals("recycling", board.value("slot_4"));
        assertEquals("woodworking", board.value("slot_5"));
        assertEquals("locked", board.value("slot_6"));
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

    @Test
    void headBoardOccupiesEverySlotAndKeepsLegacyEquippedVisible() {
        // 목적: POL-106 기관장 장비창. 기존 장착은 앞 칸에 보이고 나머지는 reserved, 쓴·열린 칸은 최대, 확장 비용 없음.
        var board = ProfessionalSlotBoard.reserved(List.of("recycling"), id -> SIZES.getOrDefault(id, 1), 9);

        assertEquals("recycling", board.value("slot_1"));
        assertEquals("recycling", board.value("slot_2"));
        assertEquals("reserved", board.value("slot_3"));
        assertEquals("reserved", board.value("slot_9"));
        assertEquals("9", board.value("used"));
        assertEquals("9", board.value("open"));
        assertEquals("", board.value("next_cost"));
    }
}
