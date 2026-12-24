package kr.shkworld.shktown.service.workbench;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.List;

/**
 * 손에 든 묶음을 조리대 투입 칸으로 옮기는 한 번의 이동 (COOK-REQ-010). 메인 스레드의 한 호출 안에서 칸에 넣은 만큼만
 * 손에서 줄이므로 복제도 유실도 생기지 않는다: 칸이 받은 개수 + 손에 남는 개수 = 원래 손의 개수.
 */
final class BoardTransfer {
    private BoardTransfer() {
    }

    /**
     * @param moved 칸에 넣은 개수 (0이면 칸이 가득 차 아무것도 옮기지 못했다)
     * @param rest  손에 남아야 할 묶음 (모두 옮겼으면 null). 호출자가 손에 되돌려 놓는다
     */
    record Result(int moved, ItemStack rest) {}

    /**
     * {@code slots}에 {@code hand}를 넣을 수 있는 만큼 넣는다. 받은 {@code hand}는 바꾸지 않는다.
     *
     * @param limit 한 번에 옮길 최대 개수 (0 이하면 손에 든 전부)
     */
    static Result move(Inventory slots, ItemStack hand, int limit) {
        int total = hand.getAmount();
        int offered = limit > 0 ? Math.min(limit, total) : total;
        var part = hand.clone();
        part.setAmount(offered);
        int left = 0;
        for (var rest : slots.addItem(part).values()) {
            left += rest.getAmount();
        }
        return rest(hand, offered - left);
    }

    /**
     * {@code targets} 칸에만 {@code hand}를 최대 {@code count}개 넣는다. 같은 아이템 묶음에 먼저 합치고, 남으면 빈 칸에 놓는다.
     * 받은 {@code hand}는 바꾸지 않는다.
     */
    static Result moveTo(Inventory slots, List<Integer> targets, ItemStack hand, int count) {
        int offered = Math.min(count, hand.getAmount());
        int left = offered;
        for (int slot : targets) {
            var there = slots.getItem(slot);
            if (there != null && !there.isEmpty() && there.isSimilar(hand)) {
                int add = Math.min(left, there.getMaxStackSize() - there.getAmount());
                if (add > 0) {
                    var merged = there.clone();
                    merged.setAmount(there.getAmount() + add);
                    slots.setItem(slot, merged);
                    left -= add;
                }
            }
        }
        for (int slot : targets) {
            var there = slots.getItem(slot);
            if (left > 0 && (there == null || there.isEmpty())) {
                var part = hand.clone();
                part.setAmount(Math.min(left, hand.getMaxStackSize()));
                slots.setItem(slot, part);
                left -= part.getAmount();
            }
        }
        return rest(hand, offered - left);
    }

    private static Result rest(ItemStack hand, int moved) {
        int total = hand.getAmount();
        if (moved >= total) {
            return new Result(moved, null);
        }
        var rest = hand.clone();
        rest.setAmount(total - moved);
        return new Result(moved, rest);
    }
}
