package kr.shkworld.shktown.service.item;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

/**
 * 거래 불가 공통 속성 (S13). 기본은 거래 가능이고 기획상 필요한 아이템만 {@link #mark}한다.
 * 표식은 PDC(shktown:untradable)이며 Lore에 통일된 "거래 불가" 줄을 붙인다. 거래·일반 컨테이너 전달 차단은
 * {@code ItemSafetyListener}가, AxTrade 거래 차단은 같은 {@link #is} 판정을 쓴다.
 */
public final class Untradable {
    private static final NamespacedKey KEY = new NamespacedKey("shktown", "untradable");
    /** 본인 전용 창고·추가 인벤토리 같은 "보관은 허용하는" 인벤토리 판정. 해당 콘텐츠가 개발될 때 등록한다. */
    private static final List<Predicate<Inventory>> SAFE_STORAGE = new CopyOnWriteArrayList<>();

    public static final Component LORE = Component.text("거래 불가", NamedTextColor.RED)
            .decoration(TextDecoration.ITALIC, false);

    private Untradable() {}

    /** 아이템에 거래 불가 표식과 통일 Lore를 붙인다 (이미 있으면 중복해서 붙이지 않는다). */
    public static ItemStack mark(ItemStack item) {
        item.editMeta(meta -> {
            meta.getPersistentDataContainer().set(KEY, PersistentDataType.BYTE, (byte) 1);
            var lore = meta.lore() == null ? new ArrayList<Component>() : new ArrayList<>(meta.lore());
            if (!lore.contains(LORE)) {
                lore.add(LORE);
            }
            meta.lore(lore);
        });
        return item;
    }

    /**
     * 정책이 바뀌어 거래 가능이 된 아이템의 식별 PDC. 이전에 지급된 아이템에 남은 거래 불가 표식을 아이템을 바꾸지 않고 무시한다.
     * 도축 입장권 {@code shktown:ticket_owner}: 2026-12-16 개발자 결정으로 기본·추가 입장권 모두 거래 가능.
     */
    private static final List<NamespacedKey> RELEASED = List.of(new NamespacedKey("shktown", "ticket_owner"));

    public static boolean is(ItemStack item) {
        if (item == null || item.isEmpty() || !item.hasItemMeta()) {
            return false;
        }
        var data = item.getItemMeta().getPersistentDataContainer();
        return data.has(KEY, PersistentDataType.BYTE) && RELEASED.stream().noneMatch(data::has);
    }

    /** 이 인벤토리에 거래 불가 아이템을 둘 수 있는가 (본인 전용 보관 공간으로 등록된 곳만). */
    public static boolean allowsStorage(Inventory inventory) {
        return SAFE_STORAGE.stream().anyMatch(rule -> rule.test(inventory));
    }

    /** 본인 전용 창고·추가 인벤토리를 등록한다. 특수 물품의 별도 보관 제한은 그 콘텐츠가 이 판정에서 처리한다. */
    public static void registerSafeStorage(Predicate<Inventory> rule) {
        SAFE_STORAGE.add(rule);
    }
}
