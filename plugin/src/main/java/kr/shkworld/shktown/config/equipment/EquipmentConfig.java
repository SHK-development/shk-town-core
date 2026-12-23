package kr.shkworld.shktown.config.equipment;

import kr.shkworld.shktown.core.equipment.BuffRange;
import kr.shkworld.shktown.core.equipment.EquipCategory;
import kr.shkworld.shktown.core.equipment.EquipOption;
import kr.shkworld.shktown.core.equipment.EquipSlot;
import kr.shkworld.shktown.core.equipment.EquipmentRules;
import kr.shkworld.shktown.core.equipment.EquipmentRules.Service;
import kr.shkworld.shktown.core.equipment.EquipmentType;
import kr.shkworld.shktown.core.equipment.HandheldKind;
import kr.shkworld.shktown.core.vitals.BuffEffect;
import org.bukkit.configuration.ConfigurationSection;

import java.time.Duration;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.random.RandomGenerator;
import java.util.regex.Pattern;

/**
 * equipment.yml (equipment.md). 품목은 모두 이 파일에 두고 코드에는 없다. 인첸트와 개조는 {@link EnchantModConfig}다.
 *
 * @param items    입는 장비 품목. 아이템 ID → 품목
 * @param handhelds 휴대 장비 품목. 아이템 ID → 품목
 * @param handheldWear 휴대 장비가 실패 한 번에 잃는 양 (처음 최대 내구도의 %)
 * @param services 분류별 수리·인첸트 제거 비용과 확률
 * @param openPresets 누구나 쓸 수 있는 프리셋 수. 1번부터 센다
 */
public record EquipmentConfig(Map<String, EquipmentType> items, Map<String, EquipmentType> handhelds, double handheldWear,
                              Map<EquipCategory, Service> services, String reviveItem, Duration mailKeep,
                              Map<String, Look> looks, long lookPrice, int openPresets) {
    /** 옷 그림 파일 이름에 그대로 들어간다. */
    /** 프리셋 번호는 1부터 이 수까지다. */
    public static final int PRESETS = 9;
    private static final Pattern LOOK_ID = Pattern.compile("[a-z0-9_]+");

    /**
     * 품목이 보이는 모습.
     *
     * @param id        겹쳐 그릴 그림 ID. 비어 있으면 갑옷 칸 품목은 아이템 그대로 보이고, 다른 품목은 보이지 않는다
     * @param coversTop 겉옷이 상의를 가리는가 (EQUIP-REQ-015)
     */
    public record Look(String id, boolean coversTop) {
        public static final Look NONE = new Look("", false);
    }

    public EquipmentConfig {
        items = Map.copyOf(items);
        handhelds = Map.copyOf(handhelds);
        looks = Map.copyOf(looks);
        services = EquipmentRules.checked(services);
    }

    public static EquipmentConfig load(ConfigurationSection config) {
        var items = new LinkedHashMap<String, EquipmentType>();
        var looks = new LinkedHashMap<String, Look>();
        each(config, "items", (id, at, item) -> {
            items.put(id, new EquipmentType(id, slots(item, at), category(item, at), buffs(item, at),
                    item.getBoolean("wedding", false)));
            looks.put(id, look(item, at));
        });
        var services = new EnumMap<EquipCategory, Service>(EquipCategory.class);
        each(config, "services", (id, at, item) -> services.put(category(id, at), new Service(item.getLong("fee"),
                item.getLong("premium-fee"), item.getLong("treasury"), item.getDouble("success-rate", -1),
                item.getDouble("wear-rate", -1))));
        int days = config.getInt("broken-mail-days", 3);
        if (days < 1) {
            throw new IllegalArgumentException("equipment.yml broken-mail-days: 1 이상이어야 합니다: " + days);
        }
        long lookPrice = config.getLong("look-price", 2_500);
        if (lookPrice < 1) {
            throw new IllegalArgumentException("equipment.yml look-price: 1 이상이어야 합니다: " + lookPrice);
        }
        int openPresets = config.getInt("open-presets", 3);
        if (openPresets < 1 || openPresets > PRESETS) {
            throw new IllegalArgumentException("equipment.yml open-presets: 1에서 " + PRESETS + " 사이여야 합니다: " + openPresets);
        }
        return new EquipmentConfig(items, handhelds(config, items), handheldWear(config), services, config.getString("revive-item", ""), Duration.ofDays(days),
                looks, lookPrice, openPresets);
    }

    private static Map<String, EquipmentType> handhelds(ConfigurationSection config, Map<String, EquipmentType> items) {
        var handhelds = new LinkedHashMap<String, EquipmentType>();
        var section = config.getConfigurationSection("handhelds");
        for (var name : section == null ? Set.<String>of() : section.getKeys(false)) {
            HandheldKind kind;
            try {
                kind = HandheldKind.valueOf(name.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException error) {
                throw new IllegalArgumentException("equipment.yml handhelds: 알 수 없는 종류입니다: " + name);
            }
            for (var id : section.getStringList(name)) {
                if (items.containsKey(id) || handhelds.put(id, EquipmentType.handheld(id, kind)) != null) {
                    throw new IllegalArgumentException("equipment.yml handhelds." + name + ": 두 번 적은 아이템입니다: " + id);
                }
            }
        }
        return handhelds;
    }

    private static double handheldWear(ConfigurationSection config) {
        double percent = config.getDouble("handheld-wear-percent", 5);
        if (!(percent > 0 && percent <= 100)) {
            throw new IllegalArgumentException("equipment.yml handheld-wear-percent: 0보다 크고 100 이하여야 합니다: " + percent);
        }
        return percent;
    }

    private static Look look(ConfigurationSection item, String at) {
        var id = item.getString("look", "");
        if (!id.isEmpty() && !LOOK_ID.matcher(id).matches()) {
            throw new IllegalArgumentException(at + ".look: 영문 소문자, 숫자, 밑줄만 쓸 수 있습니다: " + id);
        }
        return new Look(id, item.getBoolean("covers-top", false));
    }

    /** 품목의 모습. 장비 목록에 없는 아이템이면 {@link Look#NONE}. */
    public Look look(String itemId) {
        return looks.getOrDefault(itemId, Look.NONE);
    }

    private interface Entry {
        void read(String id, String at, ConfigurationSection section);
    }

    private static void each(ConfigurationSection config, String path, Entry entry) {
        var section = config.getConfigurationSection(path);
        if (section == null) {
            return;
        }
        for (var id : section.getKeys(false)) {
            var at = "equipment.yml " + path + "." + id;
            var child = section.getConfigurationSection(id);
            if (child == null) {
                throw new IllegalArgumentException(at + ": 항목의 내용이 없습니다.");
            }
            entry.read(id, at, child);
        }
    }

    private static Set<EquipSlot> slots(ConfigurationSection item, String at) {
        List<String> names = item.getStringList("slots");
        if (names.isEmpty()) {
            throw new IllegalArgumentException(at + ".slots: 부위를 하나 이상 적어야 합니다.");
        }
        var slots = EnumSet.noneOf(EquipSlot.class);
        for (var name : names) {
            slots.add(EquipSlot.byId(name).orElseThrow(
                    () -> new IllegalArgumentException(at + ".slots: 알 수 없는 부위입니다: " + name)));
        }
        return slots;
    }

    private static EquipCategory category(ConfigurationSection item, String at) {
        return category(item.getString("category", ""), at + ".category");
    }

    private static EquipCategory category(String name, String at) {
        try {
            return EquipCategory.valueOf(name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException(at + ": clothing 또는 accessory여야 합니다: " + name);
        }
    }

    private static Map<BuffEffect, Double> buffs(ConfigurationSection item, String at) {
        var buffs = new EnumMap<BuffEffect, Double>(BuffEffect.class);
        ranges(item, at).forEach((effect, range) -> {
            if (!range.fixed()) {
                throw new IllegalArgumentException(at + ".buffs." + effect + ": 기본 버프는 범위가 아니라 한 값이어야 합니다.");
            }
            buffs.put(effect, range.min().doubleValue());
        });
        return buffs;
    }

    private static Map<BuffEffect, BuffRange> ranges(ConfigurationSection item, String at) {
        var buffs = new EnumMap<BuffEffect, BuffRange>(BuffEffect.class);
        var section = item.getConfigurationSection("buffs");
        if (section == null) {
            return buffs;
        }
        for (var key : section.getKeys(false)) {
            BuffEffect effect;
            try {
                effect = BuffEffect.valueOf(key.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException error) {
                throw new IllegalArgumentException(at + ".buffs: 알 수 없는 효과입니다: " + key);
            }
            try {
                buffs.put(effect, BuffRange.parse(section.getString(key, "")));
            } catch (IllegalArgumentException error) {
                throw new IllegalArgumentException(at + ".buffs." + key + ": " + error.getMessage());
            }
        }
        return buffs;
    }
}
