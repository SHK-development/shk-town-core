package kr.shkworld.shktown.service.equipment;

import java.util.ArrayList;
import java.util.Optional;
import java.util.UUID;
import kr.shkworld.shktown.config.equipment.EnchantModConfig;
import kr.shkworld.shktown.core.equipment.Enchant;
import kr.shkworld.shktown.core.equipment.EquipCategory;
import kr.shkworld.shktown.core.equipment.EquipMod;
import kr.shkworld.shktown.core.equipment.ModTarget;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

/**
 * 개봉한 인첸트 서적과 개조서의 읽기와 쓰기 (enchant-mod.md 2·3절). 내용은 아이템의 PDC에 있어 거래·창고·재시작 뒤에도 따라다닌다.
 * 낱개마다 번호가 달라 겹쳐지지 않는다.
 */
public final class ScrollItems {
    private static final NamespacedKey UID = key("scroll_uid");
    private static final NamespacedKey OPTION = key("scroll_option");
    private static final NamespacedKey GRADE = key("scroll_grade");
    private static final NamespacedKey TARGET = key("scroll_target");
    private static final NamespacedKey LEFT = key("scroll_left");
    /** 우리가 붙인 설명 줄의 표시. 다시 쓸 때 이 줄만 지운다. */
    private static final String LINE = "shktown:scroll";

    private ScrollItems() {}

    private static NamespacedKey key(String name) {
        return new NamespacedKey("shktown", name);
    }

    /** 개봉한 인첸트 서적. 수치는 마법부여할 때 정한다. */
    public record Book(UUID uid, Enchant enchant, int grade, EquipCategory category) {
        public String title() {
            return enchant.title(grade);
        }
    }

    /**
     * 개조서.
     *
     * @param left 남은 시도 횟수
     */
    public record Scroll(UUID uid, EquipMod mod, ModTarget target, int left) {
        public Scroll used() {
            return new Scroll(uid, mod, target, left - 1);
        }
    }

    /** 목록에서 지운 인첸트의 서적은 비어 있다: 쓸 수 없고 아이템은 그대로 남는다. */
    public static Optional<Book> book(ItemStack item, EnchantModConfig config) {
        if (item == null || item.isEmpty() || !config.items().book().equals(CustomItems.id(item))) {
            return Optional.empty();
        }
        var data = item.getPersistentDataContainer();
        var enchant = config.enchants().get(data.getOrDefault(OPTION, PersistentDataType.STRING, ""));
        int grade = data.getOrDefault(GRADE, PersistentDataType.INTEGER, 0);
        try {
            var uid = UUID.fromString(data.getOrDefault(UID, PersistentDataType.STRING, ""));
            var category = EquipCategory.valueOf(data.getOrDefault(TARGET, PersistentDataType.STRING, ""));
            return enchant == null || grade < 1 || grade > enchant.maxGrade() ? Optional.empty()
                    : Optional.of(new Book(uid, enchant, grade, category));
        } catch (IllegalArgumentException damaged) {
            return Optional.empty();
        }
    }

    public static Optional<Scroll> scroll(ItemStack item, EnchantModConfig config) {
        if (item == null || item.isEmpty() || !config.items().scroll().equals(CustomItems.id(item))) {
            return Optional.empty();
        }
        var data = item.getPersistentDataContainer();
        var mod = config.mods().get(data.getOrDefault(OPTION, PersistentDataType.STRING, ""));
        int left = data.getOrDefault(LEFT, PersistentDataType.INTEGER, 0);
        try {
            var uid = UUID.fromString(data.getOrDefault(UID, PersistentDataType.STRING, ""));
            var target = ModTarget.of(data.getOrDefault(TARGET, PersistentDataType.STRING, ""));
            return mod == null || left < 1 ? Optional.empty() : Optional.of(new Scroll(uid, mod, target, left));
        } catch (IllegalArgumentException damaged) {
            return Optional.empty();
        }
    }

    public static ItemStack create(Book book, EnchantModConfig config, EquipmentTooltip tooltip, Messages messages) {
        var item = CustomItems.create(config.items().book(), 1);
        item.editMeta(meta -> {
            var data = meta.getPersistentDataContainer();
            data.set(UID, PersistentDataType.STRING, book.uid().toString());
            data.set(OPTION, PersistentDataType.STRING, book.enchant().id());
            data.set(GRADE, PersistentDataType.INTEGER, book.grade());
            data.set(TARGET, PersistentDataType.STRING, book.category().name());
            describe(meta, tooltip.enchant(messages.get("scroll.book-name", "category", tooltip.category(book.category()),
                    "name", book.title())),
                    tooltip.enchant(tooltip.range(book.enchant().effect(), book.enchant().range(book.grade()))));
        });
        return item;
    }

    public static ItemStack create(Scroll scroll, EnchantModConfig config, EquipmentTooltip tooltip, Messages messages) {
        var item = CustomItems.create(config.items().scroll(), 1);
        write(item, scroll, config, tooltip, messages);
        return item;
    }

    /** 남은 횟수가 바뀐 개조서를 다시 쓴다. */
    public static void write(ItemStack item, Scroll scroll, EnchantModConfig config, EquipmentTooltip tooltip, Messages messages) {
        item.editMeta(meta -> {
            var data = meta.getPersistentDataContainer();
            data.set(UID, PersistentDataType.STRING, scroll.uid().toString());
            data.set(OPTION, PersistentDataType.STRING, scroll.mod().id());
            data.set(TARGET, PersistentDataType.STRING, scroll.target().id());
            data.set(LEFT, PersistentDataType.INTEGER, scroll.left());
            var lines = new ArrayList<Component>();
            new java.util.TreeMap<>(scroll.mod().buffs()).forEach((effect, range) ->
                    lines.add(tooltip.mod(tooltip.range(effect, range))));
            lines.add(messages.get("scroll.mod-left", "left", scroll.left(), "tries", Math.max(scroll.left(), config.modding().tries())));
            if (messages.showsChances()) {
                lines.add(messages.get("scroll.mod-rate", "rate", EquipmentTooltip.number(config.modding().rate(0))));
            }
            describe(meta, tooltip.mod(messages.get("scroll.mod-name", "slot", scroll.target().label(), "name", scroll.mod().name())),
                    lines.toArray(Component[]::new));
        });
    }

    private static void describe(org.bukkit.inventory.meta.ItemMeta meta, Component name, Component... lines) {
        meta.customName(name.decoration(TextDecoration.ITALIC, false));
        var lore = new ArrayList<Component>();
        if (meta.lore() != null) {
            meta.lore().stream().filter(line -> !LINE.equals(line.insertion())).forEach(lore::add);
        }
        for (var line : lines) {
            lore.add(line.decoration(TextDecoration.ITALIC, false).insertion(LINE));
        }
        meta.lore(lore);
    }
}
