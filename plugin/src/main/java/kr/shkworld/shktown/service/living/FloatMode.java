package kr.shkworld.shktown.service.living;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;

/**
 * 낚싯대의 낚시찌 사용 모드 (FISHING-REQ-008, 개발자 결정 D5 수정안 2026-12-09). 켜짐 여부만 낚싯대 PDC에 저장하고
 * 낚시찌 아이템을 낚싯대 안에 보관하지 않는다. 상태는 Lore 한 줄로 보여준다.
 */
public final class FloatMode {
    private static final String LORE_PREFIX = "낚시찌 사용: ";
    private final NamespacedKey key;

    public FloatMode(JavaPlugin plugin) {
        this.key = new NamespacedKey(plugin, "fishing_float");
    }

    public boolean enabled(ItemStack rod) {
        if (rod == null || !rod.hasItemMeta()) {
            return false;
        }
        Byte value = rod.getItemMeta().getPersistentDataContainer().get(key, PersistentDataType.BYTE);
        return value != null && value == 1;
    }

    /** 상태를 뒤집고 Lore를 갱신한다. 바뀐 상태를 돌려준다. */
    public boolean toggle(ItemStack rod) {
        boolean next = !enabled(rod);
        rod.editMeta(meta -> {
            meta.getPersistentDataContainer().set(key, PersistentDataType.BYTE, (byte) (next ? 1 : 0));
            var lore = meta.lore() == null ? new ArrayList<Component>() : new ArrayList<>(meta.lore());
            lore.removeIf(line -> PlainTextComponentSerializer.plainText().serialize(line).startsWith(LORE_PREFIX));
            lore.add(Component.text(LORE_PREFIX + (next ? "켜짐" : "꺼짐"))
                    .color(next ? NamedTextColor.AQUA : NamedTextColor.GRAY)
                    .decoration(TextDecoration.ITALIC, false));
            meta.lore(lore);
        });
        return next;
    }
}
