package kr.shkworld.shktown.service.workbench;

import kr.shkworld.shktown.core.workbench.Blueprints;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.List;

/**
 * 제작 도면 아이템의 남은 기회 (제작 기획서 CRAFT-REQ-014). 아이템 ID는 품목마다 따로 있고(CRAFT-OPEN-002: items.md의
 * blueprint_* 개별 ID), 남은 기회는 아이템의 PDC({@code shktown:blueprint_chances})에 둔다. PDC가 없으면 새 도면이라
 * 기본 기회(설정 {@code blueprint.chances})다. 판정 규칙은 {@link Blueprints}에 있고, 이 클래스는 Bukkit 아이템 접근만 한다.
 * 메인 스레드 전용이다.
 */
public final class BlueprintItems {
    private static final NamespacedKey KEY = new NamespacedKey("shktown", "blueprint_chances");

    private final Messages messages;

    public BlueprintItems(Messages messages) {
        this.messages = messages;
    }

    /** 플레이어 인벤토리 안의 도면 현황. {@code next}는 다음에 쓸 도면의 남은 기회(없으면 0). */
    public record Status(int owned, int next, int tickets) {}

    public int chances(ItemStack stack, int fallback) {
        if (stack == null || !stack.hasItemMeta()) {
            return fallback;
        }
        var value = stack.getItemMeta().getPersistentDataContainer().get(KEY, PersistentDataType.INTEGER);
        return value == null ? fallback : Math.max(1, value);
    }

    /** 남은 기회를 정한 복사본 (이름 아래 "남은 기회" 안내 줄도 갱신한다). 원본은 바꾸지 않는다. */
    public ItemStack withChances(ItemStack stack, int fallback, int chances) {
        var before = chances(stack, fallback);
        var result = stack.clone();
        result.editMeta(meta -> {
            meta.getPersistentDataContainer().set(KEY, PersistentDataType.INTEGER, chances);
            var lore = meta.lore() == null ? new ArrayList<Component>() : new ArrayList<>(meta.lore());
            lore.remove(loreLine(before));
            lore.add(loreLine(chances));
            meta.lore(lore);
        });
        return result;
    }

    private Component loreLine(int chances) {
        return messages.get("workbench.blueprint.lore", "chances", chances).decoration(TextDecoration.ITALIC, false);
    }

    /** 인벤토리(보관 칸)에서 이 ID의 도면을 모두 찾는다. */
    public List<Blueprints.Candidate> candidates(Player player, String itemId, int fallback) {
        var found = new ArrayList<Blueprints.Candidate>();
        var contents = player.getInventory().getStorageContents();
        for (int slot = 0; slot < contents.length; slot++) {
            if (itemId.equals(CustomItems.id(contents[slot]))) {
                found.add(new Blueprints.Candidate(slot, chances(contents[slot], fallback)));
            }
        }
        return found;
    }

    public Status status(Player player, String itemId, Blueprints.Rules rules) {
        var candidates = candidates(player, itemId, rules.chances());
        int owned = candidates.stream().mapToInt(c -> player.getInventory().getItem(c.slot()).getAmount()).sum();
        int next = Blueprints.select(candidates, rules.pick()).map(Blueprints.Candidate::chances).orElse(0);
        return new Status(owned, next, CustomItems.count(player, rules.protectionItem()));
    }

    /** 도면이 아직 없는 새 도면 아이템 (운영자 지급·상점용). 기회는 {@code chances}로 정한다. */
    public ItemStack issue(String itemId, int chances) {
        return withChances(CustomItems.create(itemId, 1), chances, chances);
    }
}
