package kr.shkworld.shktown.service.living;

import kr.shkworld.shktown.core.living.farming.FarmingRules;

import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.Optional;
import java.util.UUID;

/**
 * 농지 구매 서류 (FARMING-DEC-004). 구매자 UUID를 아이템 PDC에 묶어 다른 플레이어는 쓸 수 없다 (기획 "양도 불가").
 * 슬롯은 서류 아이템 종류(CraftEngine ID)로 구분한다.
 */
public final class PlotDeeds {
    public record Deed(UUID owner, int slot) {}

    private final NamespacedKey key;
    private FarmingRules rules;
    private final Messages messages;

    public PlotDeeds(JavaPlugin plugin, FarmingRules rules, Messages messages) {
        this.key = new NamespacedKey(plugin, "farming_deed_owner");
        this.rules = rules;
        this.messages = messages;
    }

    public void rules(FarmingRules rules) {
        this.rules = rules;
    }

    public ItemStack create(int slot, Player owner) {
        var item = CustomItems.create(rules.deeds().get(slot).item(), 1);
        item.editMeta(meta -> {
            meta.getPersistentDataContainer().set(key, PersistentDataType.STRING, owner.getUniqueId().toString());
            var lore = meta.lore() == null ? new ArrayList<Component>() : new ArrayList<>(meta.lore());
            lore.add(messages.get("living.farming.deed-lore", "owner", owner.getName()).colorIfAbsent(NamedTextColor.GRAY)
                    .decoration(TextDecoration.ITALIC, false));
            meta.lore(lore);
        });
        return kr.shkworld.shktown.service.item.Untradable.mark(item);
    }

    /** 서류가 아니면 비어 있다. 소유자 표시가 없는 서류(운영진이 직접 만든 아이템 등)는 소유자 없음으로 본다. */
    public Optional<Deed> read(ItemStack item) {
        String id = CustomItems.id(item);
        for (var deed : rules.deeds().values()) {
            if (deed.item().equals(id)) {
                String owner = item.getItemMeta().getPersistentDataContainer().get(key, PersistentDataType.STRING);
                return Optional.of(new Deed(owner == null ? null : UUID.fromString(owner), deed.slot()));
            }
        }
        return Optional.empty();
    }

    /** 이 플레이어에게 묶인 그 슬롯의 서류를 가지고 있는가 (중복 구매 방지). */
    public boolean holds(Player player, int slot) {
        return find(player, slot) >= 0;
    }

    /** 묶인 서류 1장을 꺼낸다 (등록 성공 뒤). 없으면 false. */
    public boolean takeOne(Player player, int slot) {
        int index = find(player, slot);
        if (index < 0) {
            return false;
        }
        var inventory = player.getInventory();
        var stack = inventory.getItem(index);
        if (stack.getAmount() == 1) {
            inventory.clear(index);
        } else {
            stack.setAmount(stack.getAmount() - 1);
        }
        return true;
    }

    private int find(Player player, int slot) {
        var contents = player.getInventory().getContents();
        for (int i = 0; i < contents.length; i++) {
            var deed = read(contents[i]);
            if (deed.isPresent() && deed.get().slot() == slot && player.getUniqueId().equals(deed.get().owner())) {
                return i;
            }
        }
        return -1;
    }
}
