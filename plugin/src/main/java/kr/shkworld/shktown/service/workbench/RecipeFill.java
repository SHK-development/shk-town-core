package kr.shkworld.shktown.service.workbench;

import kr.shkworld.shktown.core.workbench.FillPlan;
import kr.shkworld.shktown.core.workbench.Recipe;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.function.Function;

/**
 * 목록에서 고른 레시피의 재료를 가방에서 조리대 칸으로 한 번에 옮긴다. 레시피에 없는 재료는 먼저 가방으로 돌려준다. 칸이 받은
 * 만큼만 가방에서 줄이고 모두 한 호출 안에서 끝나므로 복제도 유실도 없다. 옮긴 뒤 호출자가 {@link SlotStock#changed()}를
 * 불러 투입물 기록을 남긴다. 메인 스레드에서만 쓴다.
 */
public final class RecipeFill {
    private RecipeFill() {
    }

    /**
     * @param slots 아이템 ID를 놓을 수 있는 칸 (놓을 순서)
     * @param all   만들 수 있는 만큼 모두 올린다 (false면 한 회분)
     * @return false면 돌려줄 재료를 받을 자리가 가방에 없어 아무것도 옮기지 않았다
     */
    public static boolean fill(Player player, SlotStock stock, Recipe recipe, Function<String, List<Integer>> slots, boolean all) {
        var unused = stock.inputsExcept(recipe.inputs().keySet());
        if (!unused.isEmpty()) {
            if (!CustomItems.canReceive(player, unused.toArray(ItemStack[]::new))) {
                return false;
            }
            stock.clearInputsExcept(recipe.inputs().keySet());
            unused.forEach(item -> CustomItems.give(player, item));
        }
        FillPlan.plan(recipe.inputs(), stock.owned(), WorkbenchItems.ownedCounts(player), all)
                .forEach((id, count) -> move(player, stock, id, count, slots.apply(id)));
        return true;
    }

    private static void move(Player player, SlotStock stock, String id, int count, List<Integer> slots) {
        var bag = player.getInventory();
        int left = count;
        for (int slot = 0; slot < bag.getStorageContents().length && left > 0; slot++) {
            var stack = bag.getItem(slot);
            if (stack == null || !id.equals(CustomItems.id(stack))) {
                continue;
            }
            var moved = BoardTransfer.moveTo(stock.inventory(), slots, stack, left);
            if (moved.moved() > 0) {
                bag.setItem(slot, moved.rest());
                left -= moved.moved();
            }
        }
    }
}
