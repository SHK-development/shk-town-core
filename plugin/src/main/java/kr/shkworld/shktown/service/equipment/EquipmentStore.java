package kr.shkworld.shktown.service.equipment;

import kr.shkworld.shktown.core.equipment.EquipSlot;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 갑옷 칸이 아닌 부위의 장비, 프리셋에 보관한 장비와 우편 장비를 플레이어 데이터(PDC)에 둔다. 인벤토리와 같은 파일에 한 번에 저장되므로 서버가 비정상
 * 종료돼도 "인벤토리에는 있고 장비창에도 있는" 상태나 양쪽 모두 없는 상태가 생기지 않는다. DB에 따로 두면 저장 시점이 어긋난다.
 *
 * <p>읽지 못한 아이템은 지우지 않고 원본 바이트를 남긴 채 기록만 한다. 그 부위는 사용 중으로 본다.
 */
public final class EquipmentStore {
    private static final NamespacedKey WORN = new NamespacedKey("shktown", "equipment_worn");
    private static final NamespacedKey LOOKS = new NamespacedKey("shktown", "equipment_looks");
    private static final NamespacedKey HIDDEN = new NamespacedKey("shktown", "equipment_hidden");
    private static final NamespacedKey PRESETS = new NamespacedKey("shktown", "equipment_presets");
    private static final NamespacedKey PRESET = new NamespacedKey("shktown", "equipment_preset");
    private static final NamespacedKey MAIL = new NamespacedKey("shktown", "equipment_mail");
    private static final NamespacedKey ITEM = new NamespacedKey("shktown", "item");
    private static final NamespacedKey AT = new NamespacedKey("shktown", "at");
    private static final NamespacedKey UNTIL = new NamespacedKey("shktown", "until");
    private static final NamespacedKey NOTE = new NamespacedKey("shktown", "note");

    private final Logger logger;

    EquipmentStore(Logger logger) {
        this.logger = logger;
    }

    /** 부위별 장비와 읽지 못한 부위. */
    record Worn(Map<EquipSlot, ItemStack> items, Set<EquipSlot> unreadable) {}

    /**
     * 우편 장비 하나.
     *
     * @param at    넣은 시각(밀리초)
     * @param until 지우는 시각. 기한이 없으면 {@link #FOREVER}
     * @param item  읽지 못했으면 null
     */
    public record Mail(long at, long until, ItemStack item) {
        public static final long FOREVER = Long.MAX_VALUE;
    }

    Worn load(Player player) {
        return load(player, WORN);
    }

    /** 외형 칸의 장비. */
    Worn loadLooks(Player player) {
        return load(player, LOOKS);
    }

    /** 지금 입고 있는 프리셋 번호. */
    int preset(Player player) {
        return player.getPersistentDataContainer().getOrDefault(PRESET, PersistentDataType.INTEGER, 1);
    }

    void preset(Player player, int number) {
        player.getPersistentDataContainer().set(PRESET, PersistentDataType.INTEGER, number);
    }

    /** 프리셋에 보관한 장비. 지금 번호의 장비는 입고 있으므로 비어 있다. */
    Worn loadPreset(Player player, int number) {
        var presets = player.getPersistentDataContainer().get(PRESETS, PersistentDataType.TAG_CONTAINER);
        return presets == null ? new Worn(Map.of(), Set.of()) : load(presets, player, preset(number));
    }

    /** 보관한 장비 하나를 바꾼다. {@code item}이 null이면 비운다. */
    void savePreset(Player player, int number, EquipSlot slot, ItemStack item) {
        var data = player.getPersistentDataContainer();
        var presets = data.get(PRESETS, PersistentDataType.TAG_CONTAINER);
        if (presets == null) {
            presets = data.getAdapterContext().newPersistentDataContainer();
        }
        save(presets, preset(number), slot, item);
        if (presets.isEmpty()) {
            data.remove(PRESETS);
        } else {
            data.set(PRESETS, PersistentDataType.TAG_CONTAINER, presets);
        }
    }

    private static NamespacedKey preset(int number) {
        return new NamespacedKey("shktown", "preset_" + number);
    }

    private Worn load(Player player, NamespacedKey place) {
        return load(player.getPersistentDataContainer(), player, place);
    }

    private Worn load(PersistentDataContainer data, Player player, NamespacedKey place) {
        var items = new EnumMap<EquipSlot, ItemStack>(EquipSlot.class);
        var unreadable = EnumSet.noneOf(EquipSlot.class);
        var worn = data.get(place, PersistentDataType.TAG_CONTAINER);
        if (worn != null) {
            for (var slot : EquipSlot.values()) {
                var bytes = worn.get(key(slot), PersistentDataType.BYTE_ARRAY);
                if (bytes == null) {
                    continue;
                }
                var item = read(bytes, player, slot.label());
                if (item == null) {
                    unreadable.add(slot);
                } else {
                    items.put(slot, item);
                }
            }
        }
        return new Worn(items, unreadable);
    }

    /** 한 부위만 바꾼다. {@code item}이 null이면 비운다. */
    void save(Player player, EquipSlot slot, ItemStack item) {
        save(player.getPersistentDataContainer(), WORN, slot, item);
    }

    void saveLook(Player player, EquipSlot slot, ItemStack item) {
        save(player.getPersistentDataContainer(), LOOKS, slot, item);
    }

    private static void save(PersistentDataContainer data, NamespacedKey place, EquipSlot slot, ItemStack item) {
        var worn = data.get(place, PersistentDataType.TAG_CONTAINER);
        if (worn == null) {
            worn = data.getAdapterContext().newPersistentDataContainer();
        }
        if (item == null) {
            worn.remove(key(slot));
        } else {
            worn.set(key(slot), PersistentDataType.BYTE_ARRAY, item.serializeAsBytes());
        }
        if (worn.isEmpty()) {
            data.remove(place);
        } else {
            data.set(place, PersistentDataType.TAG_CONTAINER, worn);
        }
    }

    Set<EquipSlot> loadHidden(Player player) {
        var hidden = EnumSet.noneOf(EquipSlot.class);
        player.getPersistentDataContainer().getOrDefault(HIDDEN, PersistentDataType.LIST.strings(), List.of())
                .forEach(id -> EquipSlot.byId(id).ifPresent(hidden::add));
        return hidden;
    }

    void saveHidden(Player player, Set<EquipSlot> hidden) {
        if (hidden.isEmpty()) {
            player.getPersistentDataContainer().remove(HIDDEN);
        } else {
            player.getPersistentDataContainer().set(HIDDEN, PersistentDataType.LIST.strings(),
                    hidden.stream().map(EquipSlot::id).toList());
        }
    }

    List<Mail> mail(Player player) {
        var mails = new ArrayList<Mail>();
        for (var entry : entries(player)) {
            mails.add(new Mail(entry.getOrDefault(AT, PersistentDataType.LONG, 0L), until(entry),
                    read(entry.getOrDefault(ITEM, PersistentDataType.BYTE_ARRAY, new byte[0]), player, "우편")));
        }
        return mails;
    }

    int mailCount(Player player) {
        return entries(player).size();
    }

    private static long until(PersistentDataContainer entry) {
        return entry.getOrDefault(UNTIL, PersistentDataType.LONG, Mail.FOREVER);
    }

    /**
     * 기한이 지난 우편을 지운다.
     *
     * @return 지운 장비의 기록용 설명
     */
    List<String> removeExpired(Player player, long now) {
        var expired = new ArrayList<String>();
        var kept = new ArrayList<PersistentDataContainer>();
        for (var entry : entries(player)) {
            if (until(entry) <= now) {
                expired.add(entry.getOrDefault(NOTE, PersistentDataType.STRING, "?"));
            } else {
                kept.add(entry);
            }
        }
        if (!expired.isEmpty()) {
            saveMail(player, kept);
        }
        return expired;
    }

    /**
     * @param until 지우는 시각, 기한이 없으면 {@link Mail#FOREVER}
     * @param note  지울 때 로그에 남길 설명
     */
    void addMail(Player player, ItemStack item, long now, long until, String note) {
        var entries = new ArrayList<>(entries(player));
        var entry = player.getPersistentDataContainer().getAdapterContext().newPersistentDataContainer();
        entry.set(AT, PersistentDataType.LONG, now);
        if (until != Mail.FOREVER) {
            entry.set(UNTIL, PersistentDataType.LONG, until);
        }
        entry.set(NOTE, PersistentDataType.STRING, note);
        entry.set(ITEM, PersistentDataType.BYTE_ARRAY, item.serializeAsBytes());
        entries.add(entry);
        saveMail(player, entries);
    }

    void removeMail(Player player, int index) {
        var entries = new ArrayList<>(entries(player));
        entries.remove(index);
        saveMail(player, entries);
    }

    /** 이 아이템 ID의 우편을 지운다. @return 지운 아이템 개수 */
    int removeMail(Player player, java.util.Collection<String> itemIds) {
        int removed = 0;
        var kept = new ArrayList<PersistentDataContainer>();
        for (var entry : entries(player)) {
            var item = read(entry.getOrDefault(ITEM, PersistentDataType.BYTE_ARRAY, new byte[0]), player, "우편");
            if (item != null && itemIds.contains(CustomItems.id(item))) {
                removed += item.getAmount();
            } else {
                kept.add(entry);
            }
        }
        if (removed > 0) {
            saveMail(player, kept);
        }
        return removed;
    }

    private static List<PersistentDataContainer> entries(Player player) {
        return player.getPersistentDataContainer().getOrDefault(MAIL, PersistentDataType.LIST.dataContainers(), List.of());
    }

    private static void saveMail(Player player, List<PersistentDataContainer> entries) {
        if (entries.isEmpty()) {
            player.getPersistentDataContainer().remove(MAIL);
        } else {
            player.getPersistentDataContainer().set(MAIL, PersistentDataType.LIST.dataContainers(), entries);
        }
    }

    private ItemStack read(byte[] bytes, Player player, String where) {
        try {
            return ItemStack.deserializeBytes(bytes);
        } catch (RuntimeException error) {
            logger.log(Level.SEVERE, "장비를 읽지 못했습니다. 원본은 남겨 두었습니다: " + player.getUniqueId() + " " + where, error);
            return null;
        }
    }

    private static NamespacedKey key(EquipSlot slot) {
        return new NamespacedKey("shktown", slot.id());
    }
}
