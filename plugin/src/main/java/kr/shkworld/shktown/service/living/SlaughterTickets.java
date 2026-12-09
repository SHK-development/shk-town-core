package kr.shkworld.shktown.service.living;

import kr.shkworld.shktown.integration.craftengine.CustomItems;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.UUID;

/**
 * 도축 입장권 아이템: 구매자 UUID를 PDC에, 닉네임을 Lore에 기록한다. 소유자가 아닌 입장권은 세지도, 차감하지도,
 * 삭제하지도 않는다 (거래·공유 불가, 상자 보관은 허용). 거래 UI의 귀속 제한은 S13 (AxTrade).
 */
final class SlaughterTickets {
    static final String ITEM = "shktown:slaughter_ticket";
    private static final NamespacedKey OWNER = new NamespacedKey("shktown", "ticket_owner");

    private SlaughterTickets() {}

    /** 소유자가 기록된 입장권 count장. 아이템이 등록되지 않았으면 IllegalStateException. */
    static ItemStack create(Player owner, int count) {
        var item = CustomItems.create(ITEM, count);
        item.editMeta(meta -> {
            meta.getPersistentDataContainer().set(OWNER, PersistentDataType.STRING, owner.getUniqueId().toString());
            var lore = meta.lore() == null ? new ArrayList<Component>() : new ArrayList<>(meta.lore());
            lore.add(Component.text("소유자: " + owner.getName(), NamedTextColor.GRAY)
                    .decoration(TextDecoration.ITALIC, false));
            meta.lore(lore);
        });
        return item;
    }

    static boolean isTicket(ItemStack stack) {
        return ITEM.equals(CustomItems.id(stack));
    }

    static boolean ownedBy(ItemStack stack, UUID id) {
        return isTicket(stack)
                && id.toString().equals(stack.getItemMeta().getPersistentDataContainer().get(OWNER, PersistentDataType.STRING));
    }

    /** 플레이어가 소유한 입장권 수. */
    static int owned(Player player) {
        int count = 0;
        for (var stack : player.getInventory().getStorageContents()) {
            if (stack != null && ownedBy(stack, player.getUniqueId())) {
                count += stack.getAmount();
            }
        }
        return count;
    }

    /** 소유자가 아닌 (또는 소유자 없는) 입장권을 들고 있는가. 안내 문구용이며 아무것도 바꾸지 않는다. */
    static boolean holdsForeign(Player player) {
        for (var stack : player.getInventory().getStorageContents()) {
            if (stack != null && isTicket(stack) && !ownedBy(stack, player.getUniqueId())) {
                return true;
            }
        }
        return false;
    }

    /** 소유한 입장권만 count장 차감한다. 모자라면 아무것도 바꾸지 않고 false. */
    static boolean take(Player player, int count) {
        if (owned(player) < count) {
            return false;
        }
        var inventory = player.getInventory();
        var contents = inventory.getStorageContents();
        int left = count;
        for (int slot = 0; slot < contents.length && left > 0; slot++) {
            var stack = contents[slot];
            if (stack == null || !ownedBy(stack, player.getUniqueId())) {
                continue;
            }
            int taken = Math.min(left, stack.getAmount());
            left -= taken;
            if (taken == stack.getAmount()) {
                inventory.clear(slot);
            } else {
                stack.setAmount(stack.getAmount() - taken);
                inventory.setItem(slot, stack);
            }
        }
        return true;
    }

    /** count장을 한 번에 받을 빈 공간이 있는가 (출금 전에 확인한다). */
    static boolean hasRoom(Player player, int count) {
        var sample = create(player, 1);
        int room = 0;
        for (var stack : player.getInventory().getStorageContents()) {
            if (stack == null || stack.isEmpty()) {
                room += sample.getMaxStackSize();
            } else if (stack.isSimilar(sample)) {
                room += sample.getMaxStackSize() - stack.getAmount();
            }
        }
        return room >= count;
    }

    /** 공간이 있을 때만 호출한다. 넘치는 양이 있으면 그 수를 돌려준다 (정상이면 0). */
    static int give(Player player, int count) {
        return player.getInventory().addItem(create(player, count)).values().stream().mapToInt(ItemStack::getAmount).sum();
    }
}
