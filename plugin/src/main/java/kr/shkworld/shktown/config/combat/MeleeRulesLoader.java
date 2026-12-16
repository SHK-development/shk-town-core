package kr.shkworld.shktown.config.combat;

import kr.shkworld.shktown.core.combat.MeleeRules;
import kr.shkworld.shktown.core.combat.MeleeRules.Kind;
import org.bukkit.configuration.ConfigurationSection;

import java.util.EnumMap;
import java.util.LinkedHashMap;

/** config.yml {@code melee}: 공격 간격, 구분별 피해, 아이템 ID 접두사 → 구분. */
public final class MeleeRulesLoader {
    private MeleeRulesLoader() {}

    public static MeleeRules load(ConfigurationSection config) {
        var melee = config.getConfigurationSection("melee");
        if (melee == null) {
            throw new IllegalArgumentException("config.yml에 melee 설정이 없습니다.");
        }
        var damage = new EnumMap<Kind, Double>(Kind.class);
        var damageSection = melee.getConfigurationSection("damage");
        var itemSection = melee.getConfigurationSection("items");
        if (damageSection == null || itemSection == null) {
            throw new IllegalArgumentException("config.yml melee.damage·melee.items가 필요합니다.");
        }
        for (var kind : Kind.values()) {
            damage.put(kind, damageSection.getDouble(kind.name().toLowerCase(), -1));
        }
        var prefixes = new LinkedHashMap<String, Kind>();
        for (var kind : Kind.values()) {
            for (String prefix : itemSection.getStringList(kind.name().toLowerCase())) {
                if (prefixes.put(prefix, kind) != null) {
                    throw new IllegalArgumentException("melee.items에 같은 접두사가 두 번 있습니다: " + prefix);
                }
            }
        }
        return new MeleeRules(kr.shkworld.shktown.config.ConfigInts.optional(melee, "interval-ticks", 10), damage, prefixes);
    }
}
