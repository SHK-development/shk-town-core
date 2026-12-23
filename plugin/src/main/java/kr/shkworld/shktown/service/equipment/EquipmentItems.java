package kr.shkworld.shktown.service.equipment;

import kr.shkworld.shktown.config.equipment.EquipmentConfig;
import kr.shkworld.shktown.core.equipment.EquipOption;
import kr.shkworld.shktown.core.equipment.EquipmentState;
import kr.shkworld.shktown.core.equipment.EquipmentType;
import kr.shkworld.shktown.core.vitals.BuffEffect;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import net.kyori.adventure.text.Component;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 장비 아이템의 내구도·인첸트·개조서 읽기와 쓰기 (equipment.md 1.3·1.4). 값은 아이템의 PDC {@code shktown:equipment}에 있어 거래·창고·
 * 재시작 뒤에도 따라다닌다. 바닐라 내구도는 쓰지 않는다: 맞을 때마다 닳기 때문이다. 대신 부서지지 않게 표시해 둔다.
 */
public final class EquipmentItems {
    private static final NamespacedKey STATE = key("equipment");
    private static final NamespacedKey UID = key("uid");
    private static final NamespacedKey NOW = key("now");
    private static final NamespacedKey MAX = key("max");
    private static final NamespacedKey ENCHANT = key("enchant");
    private static final NamespacedKey MOD = key("mod");
    private static final NamespacedKey ID = key("id");
    private static final NamespacedKey BUFFS = key("buffs");
    /** 우리가 붙인 설명 줄의 표시. 화면에는 보이지 않고, 다시 쓸 때 이 줄만 지운다. */
    private static final String LINE = "shktown:equipment";

    private EquipmentItems() {}

    private static NamespacedKey key(String name) {
        return new NamespacedKey("shktown", name);
    }

    /**
     * 장비 한 개.
     *
     * @param uid 낱개마다 다른 번호. 아직 한 번도 기록하지 않은 새 장비면 null
     */
    public record Gear(EquipmentType type, EquipmentState state, UUID uid) {
        public Gear with(EquipmentState next) {
            return new Gear(type, next, uid);
        }

        public boolean broken() {
            return type.durable() && state.broken();
        }
    }

    /** 장비 목록에 있는 아이템이면 그 상태. 기록이 없으면 새 장비(10/10)로 본다. */
    public static Optional<Gear> read(ItemStack item, EquipmentConfig config) {
        if (item == null || item.isEmpty()) {
            return Optional.empty();
        }
        var type = config.items().get(CustomItems.id(item));
        if (type == null) {
            return Optional.empty();
        }
        var data = item.getPersistentDataContainer().get(STATE, PersistentDataType.TAG_CONTAINER);
        if (data == null) {
            return Optional.of(new Gear(type, EquipmentState.fresh(), null));
        }
        int max = Math.max(0, data.getOrDefault(MAX, PersistentDataType.INTEGER, EquipmentState.NEW_DURABILITY));
        int now = Math.clamp(data.getOrDefault(NOW, PersistentDataType.INTEGER, max), 0, max);
        var uid = data.get(UID, PersistentDataType.STRING);
        return Optional.of(new Gear(type, new EquipmentState(now, max, option(data, ENCHANT), option(data, MOD)),
                uuid(uid)));
    }

    /** 밖에서 고쳐 깨진 번호는 없는 것으로 본다. 다음에 상태를 쓸 때 새 번호를 받는다. */
    private static UUID uuid(String text) {
        try {
            return text == null ? null : UUID.fromString(text);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** 상태를 아이템에 쓰고 설명 줄을 새로 붙인다. 번호가 없던 장비는 이때 번호를 받는다. */
    public static void write(ItemStack item, Gear gear, EquipmentTooltip tooltip) {
        var plain = CustomItems.displayName(gear.type().itemId());
        item.editMeta(meta -> {
            var name = tooltip.name(gear, meta.hasItemName() ? meta.itemName() : Component.text(plain), plain);
            var data = meta.getPersistentDataContainer();
            var state = data.getAdapterContext().newPersistentDataContainer();
            state.set(UID, PersistentDataType.STRING, (gear.uid() == null ? UUID.randomUUID() : gear.uid()).toString());
            state.set(NOW, PersistentDataType.INTEGER, gear.state().durability());
            state.set(MAX, PersistentDataType.INTEGER, gear.state().max());
            option(state, ENCHANT, gear.state().enchant());
            option(state, MOD, gear.state().mod());
            data.set(STATE, PersistentDataType.TAG_CONTAINER, state);
            meta.setUnbreakable(true);
            meta.addItemFlags(ItemFlag.HIDE_UNBREAKABLE);
            var lore = new ArrayList<Component>();
            if (meta.lore() != null) {
                meta.lore().stream().filter(line -> !LINE.equals(line.insertion())).forEach(lore::add);
            }
            tooltip.lines(gear).forEach(line -> lore.add(line.insertion(LINE)));
            meta.lore(lore);
            if (name.isPresent()) {
                meta.customName(name.get().insertion(LINE));
            } else if (meta.hasCustomName() && LINE.equals(meta.customName().insertion())) {
                meta.customName(null);
            }
        });
    }

    private static EquipOption option(PersistentDataContainer data, NamespacedKey key) {
        var option = data.get(key, PersistentDataType.TAG_CONTAINER);
        if (option == null) {
            return null;
        }
        return new EquipOption(option.getOrDefault(ID, PersistentDataType.STRING, ""),
                decode(option.getOrDefault(BUFFS, PersistentDataType.STRING, "")));
    }

    private static void option(PersistentDataContainer data, NamespacedKey key, EquipOption option) {
        if (option == null) {
            return;
        }
        var saved = data.getAdapterContext().newPersistentDataContainer();
        saved.set(ID, PersistentDataType.STRING, option.id());
        saved.set(BUFFS, PersistentDataType.STRING, encode(option.buffs()));
        data.set(key, PersistentDataType.TAG_CONTAINER, saved);
    }

    /** {@code MAX_HEALTH=4.0;SPEED=0.001} */
    static String encode(Map<BuffEffect, Double> buffs) {
        var text = new StringBuilder();
        new java.util.TreeMap<>(buffs).forEach((effect, value) ->
                text.append(text.isEmpty() ? "" : ";").append(effect.name()).append('=').append(value));
        return text.toString();
    }

    /** 지금 없는 효과 이름은 건너뛴다: 효과를 없앤 뒤에도 장비를 읽을 수 있어야 한다. */
    static Map<BuffEffect, Double> decode(String text) {
        var buffs = new EnumMap<BuffEffect, Double>(BuffEffect.class);
        for (var part : text.split(";")) {
            int at = part.indexOf('=');
            if (at > 0) {
                try {
                    buffs.put(BuffEffect.valueOf(part.substring(0, at)), Double.parseDouble(part.substring(at + 1)));
                } catch (IllegalArgumentException ignored) {
                    // 없어진 효과
                }
            }
        }
        return buffs;
    }
}
