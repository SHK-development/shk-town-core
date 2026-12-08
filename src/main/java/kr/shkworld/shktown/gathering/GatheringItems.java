package kr.shkworld.shktown.gathering;

import net.momirealms.craftengine.bukkit.api.CraftEngineItems;
import net.momirealms.craftengine.core.item.ItemBuildContext;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.Map;

/** CraftEngine 아이템 생성·확인·차감·지급. 생활 직업(채광·벌목·낚시)이 함께 쓴다. */
public final class GatheringItems {
    private GatheringItems() {}

    public static String id(ItemStack item) {
        if (item == null || item.isEmpty()) {
            return "";
        }
        var key = CraftEngineItems.getCustomItemId(item);
        return key == null ? "" : key.toString();
    }

    public static ItemStack create(String id, int count) {
        var definition = CraftEngineItems.byId(id);
        if (definition == null) {
            throw new IllegalStateException("미등록 CraftEngine 아이템: " + id);
        }
        var item = definition.buildBukkitItem(ItemBuildContext.empty());
        item.setAmount(count);
        return item;
    }

    public static boolean has(Player player, Map<String, Integer> materials) {
        var contents = player.getInventory().getStorageContents();
        for (var entry : materials.entrySet()) {
            int count = 0;
            for (var stack : contents) {
                if (entry.getKey().equals(id(stack))) {
                    count += stack.getAmount();
                }
            }
            if (count < entry.getValue()) {
                return false;
            }
        }
        return true;
    }

    public static void take(Player player, Map<String, Integer> materials) {
        var inventory = player.getInventory();
        var contents = inventory.getStorageContents();
        for (int slot = 0; slot < contents.length; slot++) {
            var stack = contents[slot];
            String id = id(stack);
            int needed = materials.getOrDefault(id, 0);
            if (needed == 0) {
                continue;
            }
            int taken = Math.min(needed, stack.getAmount());
            materials.put(id, needed - taken);
            int left = stack.getAmount() - taken;
            if (left == 0) {
                inventory.clear(slot);
            } else {
                stack.setAmount(left);
                inventory.setItem(slot, stack);
            }
        }
    }

    public static void give(Player player, ItemStack item) {
        player.getInventory().addItem(item).values()
                .forEach(stack -> player.getWorld().dropItemNaturally(player.getLocation(), stack));
    }
}
