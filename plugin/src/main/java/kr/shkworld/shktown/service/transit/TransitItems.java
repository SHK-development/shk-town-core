package kr.shkworld.shktown.service.transit;

import java.util.Optional;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/** 교통 모델로 쓰는 아이템: 바닐라 재질 또는 CraftEngine 아이템 ID. */
final class TransitItems {
    private TransitItems() {
    }

    /** @return 그런 아이템이 없으면 비어 있다 */
    static Optional<ItemStack> find(String id) {
        var vanilla = Material.matchMaterial(id);
        if (vanilla != null && vanilla.isItem()) {
            return Optional.of(new ItemStack(vanilla));
        }
        try {
            return Optional.of(CustomItems.create(id, 1));
        } catch (IllegalStateException e) {
            return Optional.empty();
        }
    }
}
