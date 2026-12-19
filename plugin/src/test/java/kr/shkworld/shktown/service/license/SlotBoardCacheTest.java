package kr.shkworld.shktown.service.license;

import kr.shkworld.shktown.core.license.ProfessionalSlotBoard;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** L4 D7: 장착·해제·확장 뒤 수첩 칸이 옛 값을 보여 주지 않는다. */
class SlotBoardCacheTest {
    private final UUID player = UUID.randomUUID();
    private final SlotBoardCache cache = new SlotBoardCache(3_000);

    private static ProfessionalSlotBoard board(String... equipped) {
        return ProfessionalSlotBoard.of(List.of(equipped), id -> 1, 3, 9, 1_500);
    }

    @Test
    void 장착하면_첫_조회부터_옛_칸을_보여_주지_않는다() {
        assertTrue(cache.put(player, cache.version(player), board("recycling"), 1_000));
        assertEquals("recycling", cache.board(player).value("slot_1"));
        assertFalse(cache.stale(player, 2_000));

        cache.invalidate(player); // 장착 커밋

        assertNull(cache.board(player), "다시 읽기 전에는 빈 값");
        assertTrue(cache.stale(player, 2_000), "바로 다시 읽는다");
        assertTrue(cache.put(player, cache.version(player), board("theft"), 2_100));
        assertEquals("theft", cache.board(player).value("slot_1"));
    }

    @Test
    void 바뀌기_전에_시작한_읽기는_버린다() {
        long before = cache.version(player); // 장착 전에 읽기 시작
        cache.invalidate(player);            // 그 사이 장착 커밋
        assertFalse(cache.put(player, before, board("recycling"), 1_000), "옛 칸을 넣지 않는다");
        assertNull(cache.board(player));
        assertTrue(cache.put(player, cache.version(player), board("theft"), 1_100));
        assertEquals("theft", cache.board(player).value("slot_1"));
    }

    @Test
    void 오래되면_다시_읽고_나가면_지운다() {
        assertTrue(cache.stale(player, 0), "처음에는 값이 없다");
        cache.put(player, cache.version(player), board("theft"), 1_000);
        assertFalse(cache.stale(player, 4_000));
        assertTrue(cache.stale(player, 4_001));
        cache.remove(player);
        assertNull(cache.board(player));
    }
}
