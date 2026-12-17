package kr.shkworld.shktown.service.repair;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 툴팁 줄 갱신이 다른 아이템 설명을 지우지 않고 자기 줄만 다시 쓰는지 (줄 판별 규칙). */
class RepairItemsTest {
    @Test
    void recognisesOnlyItsOwnTooltipLines() {
        assertTrue(RepairItems.ours("내구도 12 / 200"));
        assertTrue(RepairItems.ours("누적 수리 성공 3회"));
        assertTrue(RepairItems.ours("고장 · 수리 필요"));
    }

    @Test
    void leavesOtherLoreAlone() {
        assertFalse(RepairItems.ours("경찰 지급 장비"));
        assertFalse(RepairItems.ours("내구도 높음"));
        assertFalse(RepairItems.ours("누적 수리 성공 많음"));
        assertFalse(RepairItems.ours(""));
    }
}
