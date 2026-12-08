package kr.shkworld.shktown.core.living.fishing;

import java.util.ArrayList;
import java.util.List;

/**
 * 지급 수량을 아이템의 실제 최대 스택 단위로 나눈다 (FISHING-REQ-013). 최대 스택이 64라고 가정하지 않는다 (기획자가
 * 한 세트 20개를 검토 중, FISHING-OPEN-007). 최대 스택 값은 {@code ItemStack#getMaxStackSize()}에서 받는다.
 */
public final class Stacks {
    private Stacks() {}

    public static List<Integer> split(int amount, int maxStack) {
        if (amount < 0 || maxStack < 1) {
            throw new IllegalArgumentException("amount=" + amount + ", maxStack=" + maxStack);
        }
        var parts = new ArrayList<Integer>();
        for (int left = amount; left > 0; left -= maxStack) {
            parts.add(Math.min(left, maxStack));
        }
        return List.copyOf(parts);
    }
}
