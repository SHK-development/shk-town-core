package kr.shkworld.shktown.service.profession;

import kr.shkworld.shktown.config.profession.ProfessionConfig;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.service.item.Untradable;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 전문 라이선스 자격증 아이템 (공통 라이센스 §3.다). 거래 불가 표식과 소유자 UUID를 붙인다. 자격증은 장착 요청의 표식일
 * 뿐이며, 보유·장착의 기준은 DB다 (복제된 자격증으로는 두 번 장착할 수 없다).
 */
public final class Certificates {
    private static final NamespacedKey OWNER = new NamespacedKey("shktown", "certificate_owner");

    private Map<String, ProfessionConfig> byItem;

    public Certificates(Collection<ProfessionConfig> professions) {
        professions(professions);
    }

    /** 켜진 직업 목록을 바꾼다 (직업 설정을 다시 읽은 뒤). */
    public void professions(Collection<ProfessionConfig> professions) {
        var next = new HashMap<String, ProfessionConfig>();
        professions.forEach(profession -> next.put(profession.certificateItem(), profession));
        byItem = Map.copyOf(next);
    }

    public ItemStack create(ProfessionConfig profession, UUID owner) {
        var item = CustomItems.create(profession.certificateItem(), 1);
        item.editMeta(meta -> meta.getPersistentDataContainer().set(OWNER, PersistentDataType.STRING, owner.toString()));
        return Untradable.mark(item);
    }

    public Optional<ProfessionConfig> profession(ItemStack item) {
        return Optional.ofNullable(byItem.get(CustomItems.id(item)));
    }

    /** 이 플레이어가 장착할 수 있는 {@code profession} 자격증인가. */
    public static boolean usable(ItemStack item, ProfessionConfig profession, UUID player) {
        return item != null && profession.certificateItem().equals(CustomItems.id(item)) && ownedBy(item, player);
    }

    /** 소유자가 다르면 false. 소유자 표식이 없는 자격증(운영진이 CraftEngine으로 직접 준 것 등)은 누구나 쓸 수 있다. */
    public static boolean ownedBy(ItemStack item, UUID player) {
        if (!item.hasItemMeta()) {
            return true;
        }
        var owner = item.getItemMeta().getPersistentDataContainer().get(OWNER, PersistentDataType.STRING);
        return owner == null || owner.equals(player.toString());
    }
}
