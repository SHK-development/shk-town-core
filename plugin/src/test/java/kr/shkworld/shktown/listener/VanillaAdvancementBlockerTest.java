package kr.shkworld.shktown.listener;

import org.bukkit.NamespacedKey;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** POL-067: 바닐라(minecraft:)만 막고 자체 콘텐츠(shktown:·CraftEngine)는 건드리지 않는다. */
class VanillaAdvancementBlockerTest {
    @Test
    void onlyTheMinecraftNamespaceIsBlocked() {
        assertTrue(VanillaAdvancementBlocker.vanilla(NamespacedKey.minecraft("story/root")));
        assertTrue(VanillaAdvancementBlocker.vanilla(NamespacedKey.minecraft("recipes/misc/crafting_table")));
        assertFalse(VanillaAdvancementBlocker.vanilla(new NamespacedKey("shktown", "first_harvest")));
        assertFalse(VanillaAdvancementBlocker.vanilla(new NamespacedKey("craftengine", "shktown_slaughter_knife")));
        assertFalse(VanillaAdvancementBlocker.vanilla(null));
    }
}
