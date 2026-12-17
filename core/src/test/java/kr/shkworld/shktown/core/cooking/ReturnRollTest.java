package kr.shkworld.shktown.core.cooking;

import kr.shkworld.shktown.core.common.StackFit;
import kr.shkworld.shktown.core.cooking.ReturnRoll.Outcome;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/** 그릇 반환 판정 (COOK-REQ-031·032): 칸 여유가 있으면 90%/10%, 없으면 100% 파괴. */
class ReturnRollTest {
    @Test
    void roomLeftReturnsAboutNinetyPercent() {
        var random = new Random(20261218);
        int trials = 50_000, returned = 0;
        for (int i = 0; i < trials; i++) {
            if (ReturnRoll.roll(true, 90, random) == Outcome.RETURNED) {
                returned++;
            }
        }
        assertEquals(0.90, returned / (double) trials, 0.01);
    }

    @Test
    void noRoomAlwaysDestroysWithoutRolling() {
        var random = new Random(1) {
            @Override
            public int nextInt(int bound) {
                throw new AssertionError("여유가 없으면 확률을 굴리지 않는다");
            }
        };
        assertEquals(Outcome.NO_SPACE, ReturnRoll.roll(false, 100, random));
    }

    @Test
    void configurableBoundaries() {
        var random = new Random(7);
        for (int i = 0; i < 1000; i++) {
            assertEquals(Outcome.RETURNED, ReturnRoll.roll(true, 100, random), "콩통조림 캔은 항상 돌려준다");
            assertEquals(Outcome.BROKEN, ReturnRoll.roll(true, 0, random));
        }
        assertThrows(IllegalArgumentException.class, () -> ReturnRoll.roll(true, 101, random));
        assertThrows(IllegalArgumentException.class, () -> ReturnRoll.roll(true, -1, random));
    }

    /** 칸 여유 판정에 쓰는 시뮬레이션: 빈 칸 또는 같은 그릇 묶음에 합칠 여유. */
    @Test
    void roomMeansEmptySlotOrStackWithSpace() {
        int bowl = 1, other = 2;
        var request = List.of(new StackFit.Request(bowl, 1, 20));
        var full = new java.util.ArrayList<StackFit.Slot>();
        for (int i = 0; i < 36; i++) {
            full.add(new StackFit.Slot(other, 64, 64));
        }
        assertFalse(StackFit.fits(full, request), "칸이 가득 차고 그릇 묶음이 없으면 여유 없음");
        full.set(5, new StackFit.Slot(bowl, 19, 20));
        assertTrue(StackFit.fits(full, request), "그릇 묶음에 합칠 여유가 있으면 반환 가능");
        full.set(5, new StackFit.Slot(bowl, 20, 20));
        assertFalse(StackFit.fits(full, request), "그릇 묶음이 가득이면 여유 없음");
        full.set(9, new StackFit.Slot(StackFit.EMPTY, 0, 64));
        assertTrue(StackFit.fits(full, request), "빈 칸이 있으면 반환 가능");
    }
}
