package kr.shkworld.shktown.core.living.fishing;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 지급 수량 분할 (POLICIES-POL-057 최대 스택 20). CustomItems.give와 낚시 보상이 함께 쓴다. */
class StacksTest {
    @Test
    void amountOverMaxStackIsSplitWithoutLoss() {
        // 잡는 버그: 20을 넘는 묶음이 한 칸에 남거나, 나머지(5)가 사라지거나, 0짜리 묶음이 생기는 것
        assertEquals(List.of(20, 20, 5), Stacks.split(45, 20));
        assertEquals(List.of(20, 20), Stacks.split(40, 20));
        assertEquals(List.of(7), Stacks.split(7, 20));
        assertEquals(List.of(1, 1, 1), Stacks.split(3, 1));
        assertEquals(List.of(), Stacks.split(0, 20));
    }

    @Test
    void invalidInputIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> Stacks.split(-1, 20));
        assertThrows(IllegalArgumentException.class, () -> Stacks.split(5, 0));
    }
}
