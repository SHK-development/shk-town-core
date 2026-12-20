package kr.shkworld.shktown.service.workbench;

import kr.shkworld.shktown.integration.craftengine.CustomItems;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.HashMap;
import java.util.Map;

/** 플레이어 인벤토리를 재료·결과 보관처로 쓴다 (공통 작업대의 기존 동작). */
public record PlayerStock(Player player) implements WorkbenchStock {
    @Override
    public boolean has(Map<String, Integer> items) {
        return CustomItems.has(player, items);
    }

    @Override
    public void take(Map<String, Integer> items) {
        CustomItems.take(player, new HashMap<>(items));
    }

    @Override
    public boolean canReceive(ItemStack... items) {
        return CustomItems.canReceive(player, items);
    }

    @Override
    public void give(ItemStack item) {
        CustomItems.give(player, item);
    }

    @Override
    public Map<String, Integer> owned() {
        return WorkbenchItems.ownedCounts(player);
    }
}
