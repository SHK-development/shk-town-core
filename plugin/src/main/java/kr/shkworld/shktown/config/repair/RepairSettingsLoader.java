package kr.shkworld.shktown.config.repair;

import kr.shkworld.shktown.config.repair.RepairSettings.Facility;
import kr.shkworld.shktown.core.repair.AgencyEquipment;
import kr.shkworld.shktown.core.repair.RepairProfile;
import kr.shkworld.shktown.core.repair.RepairTier;
import kr.shkworld.shktown.core.treasury.TreasuryTypes;
import kr.shkworld.shktown.core.vitals.Work;
import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** repair.yml → {@link RepairSettings}. 형식이 틀리면 {@link IllegalArgumentException} (수리를 켜지 않는다). */
public final class RepairSettingsLoader {
    private RepairSettingsLoader() {}

    public static RepairSettings load(ConfigurationSection yaml) {
        int greenMin = whole(yaml.get("tiers.green-min"), "tiers.green-min");
        int yellowMin = whole(yaml.get("tiers.yellow-min"), "tiers.yellow-min");
        int success = whole(yaml.get("success-percent"), "success-percent");
        int destroyBase = whole(yaml.get("destroy-base-percent"), "destroy-base-percent");
        int destroyStep = whole(yaml.get("destroy-step"), "destroy-step");
        boolean protection = yaml.getBoolean("protection.enabled", false);

        var facilities = new LinkedHashMap<String, Facility>();
        var general = yaml.getConfigurationSection("facilities");
        if (general == null) {
            throw new IllegalArgumentException("facilities 섹션이 없습니다.");
        }
        for (var id : general.getKeys(false)) {
            var section = requireSection(general, id, "facilities." + id);
            var profile = at("facilities." + id, () -> new RepairProfile(id, greenMin, yellowMin,
                    fees(section.getConfigurationSection("fees"), "facilities." + id + ".fees"), success, destroyBase,
                    destroyStep, whole(section.get("destroy-multiplier"), "facilities." + id + ".destroy-multiplier"),
                    protection));
            facilities.put(id, new Facility(id, profile, null, refs(section, "facilities." + id)));
        }

        var agencyBase = yaml.getConfigurationSection("provisional.agency");
        var agencyIds = new LinkedHashMap<String, List<String>>();
        var equipmentSection = yaml.getConfigurationSection("equipment.agencies");
        if (equipmentSection != null) {
            for (var agency : equipmentSection.getKeys(false)) {
                agencyIds.put(agency, equipmentSection.getStringList(agency));
            }
        }
        if (agencyBase != null) {
            var institutions = agencyBase.getConfigurationSection("institutions");
            if (institutions != null) {
                for (var id : institutions.getKeys(false)) {
                    if (facilities.containsKey(id)) {
                        throw new IllegalArgumentException("시설 ID가 겹칩니다: " + id);
                    }
                    var section = requireSection(institutions, id, "provisional.agency.institutions." + id);
                    var account = section.getString("account", "");
                    if (!TreasuryTypes.validAccountId(account)) {
                        throw new IllegalArgumentException("provisional.agency.institutions." + id + ".account 형식이 올바르지 않습니다: " + account);
                    }
                    var profile = at("provisional.agency", () -> new RepairProfile(id, greenMin, yellowMin,
                            fees(agencyBase.getConfigurationSection("fees"), "provisional.agency.fees"),
                            whole(agencyBase.get("success-percent"), "provisional.agency.success-percent"), destroyBase,
                            destroyStep, whole(agencyBase.get("destroy-multiplier"), "provisional.agency.destroy-multiplier"),
                            protection && agencyBase.getBoolean("protection", false)));
                    facilities.put(id, new Facility(id, profile, account, refs(section, "provisional.agency.institutions." + id)));
                }
            }
        }
        double distance = yaml.getDouble("open-distance", 12);
        if (distance <= 0) {
            throw new IllegalArgumentException("open-distance는 0보다 커야 합니다: " + distance);
        }
        var item = yaml.getString("protection.item", "");
        if (item.isBlank()) {
            throw new IllegalArgumentException("protection.item이 비어 있습니다.");
        }
        return new RepairSettings(yaml.getBoolean("enabled", true), distance, Map.copyOf(facilities), protection, item,
                yaml.getBoolean("stat-bonus.enabled", false), new AgencyEquipment(agencyIds), workWear(yaml));
    }

    /** 현장 파일에 줄이 없으면 1이다. */
    private static Map<Work, Integer> workWear(ConfigurationSection yaml) {
        var wear = new EnumMap<Work, Integer>(Work.class);
        for (var work : Work.values()) {
            var path = "work-wear." + work.key();
            int amount = yaml.contains(path) ? whole(yaml.get(path), path) : 1;
            if (amount < 0) {
                throw new IllegalArgumentException(path + "는 0 이상이어야 합니다: " + amount);
            }
            wear.put(work, amount);
        }
        return Map.copyOf(wear);
    }

    private static Map<RepairTier, Long> fees(ConfigurationSection section, String path) {
        if (section == null) {
            throw new IllegalArgumentException(path + " 가 없습니다.");
        }
        var fees = new EnumMap<RepairTier, Long>(RepairTier.class);
        for (var tier : RepairTier.values()) {
            int fee = whole(section.get(tier.key()), path + "." + tier.key());
            if (fee < 1) {
                throw new IllegalArgumentException("수리비는 1 이상이어야 합니다: " + path + "." + tier.key() + " = " + fee);
            }
            fees.put(tier, (long) fee);
        }
        return fees;
    }

    private static List<String> refs(ConfigurationSection section, String path) {
        var list = new ArrayList<String>();
        for (var ref : section.getStringList("refs")) {
            if (ref.isBlank()) {
                throw new IllegalArgumentException(path + ".refs에 빈 항목이 있습니다.");
            }
            list.add(ref);
        }
        return List.copyOf(list);
    }

    private static ConfigurationSection requireSection(ConfigurationSection parent, String key, String path) {
        var section = parent.getConfigurationSection(key);
        if (section == null) {
            throw new IllegalArgumentException(path + " 형식이 올바르지 않습니다.");
        }
        return section;
    }

    private static <T> T at(String path, java.util.function.Supplier<T> build) {
        try {
            return build.get();
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(path + ": " + e.getMessage(), e);
        }
    }

    /** 정수(int·long)만. 소수·문자는 거부. */
    static int whole(Object value, String path) {
        if (value instanceof Integer || value instanceof Long) {
            long number = ((Number) value).longValue();
            if (number < Integer.MIN_VALUE || number > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("값이 너무 큽니다: " + path + " = " + value);
            }
            return (int) number;
        }
        throw new IllegalArgumentException("정수가 필요합니다: " + path + " = " + value);
    }
}
