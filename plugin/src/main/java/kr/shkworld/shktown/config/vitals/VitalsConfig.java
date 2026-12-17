package kr.shkworld.shktown.config.vitals;

import kr.shkworld.shktown.core.vitals.BuffEffect;
import kr.shkworld.shktown.core.vitals.BuffKind;
import kr.shkworld.shktown.core.vitals.VitalRules;
import kr.shkworld.shktown.core.vitals.Work;
import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * vitals.yml (POLICIES-POL-089): 능력치 목록(설정 순서)과 버프 표시 정보. 잘못된 값은 예외로 알린다 (기동 로그).
 *
 * @param vitals    능력치 규칙, 설정 순서
 * @param buffs     버프 종류 ID → 표시 정보
 * @param popups    Core가 접속 때 띄우는 BetterHud 팝업 (체력·능력치 한 줄과 버프 칸, UI/UX 2026-12-16)
 */
public record VitalsConfig(List<VitalRules> vitals, Map<String, BuffKind> buffs, List<String> popups) {
    public VitalsConfig {
        vitals = List.copyOf(vitals);
        buffs = Collections.unmodifiableMap(new LinkedHashMap<>(buffs));
        popups = List.copyOf(popups);
    }

    public static VitalsConfig load(ConfigurationSection config) {
        var vitals = new ArrayList<VitalRules>();
        var section = config.getConfigurationSection("vitals");
        if (section != null) {
            for (var id : section.getKeys(false)) {
                vitals.add(vital(id, section.getConfigurationSection(id)));
            }
        }
        var buffs = new LinkedHashMap<String, BuffKind>();
        var buffSection = config.getConfigurationSection("buffs");
        if (buffSection != null) {
            for (var key : buffSection.getKeys(false)) {
                var label = buffSection.getString(key + ".label");
                var icon = buffSection.getString(key + ".icon");
                if (label == null || icon == null) {
                    throw new IllegalArgumentException("vitals.yml buffs." + key + "에 label·icon이 필요합니다");
                }
                var effectName = buffSection.getString(key + ".effect");
                BuffEffect effect = null;
                if (effectName != null) {
                    try {
                        effect = BuffEffect.valueOf(effectName.toUpperCase(Locale.ROOT));
                    } catch (IllegalArgumentException error) {
                        throw new IllegalArgumentException("vitals.yml buffs." + key + ".effect를 알 수 없습니다: " + effectName);
                    }
                }
                buffs.put(key, new BuffKind(key, label, icon, effect, buffSection.getDouble(key + ".value")));
            }
        }
        var popups = config.isList("hud-popups") ? config.getStringList("hud-popups") : List.of("shk_vitals", "shk_buff");
        return new VitalsConfig(vitals, buffs, popups.stream().filter(popup -> !popup.isBlank()).distinct().toList());
    }

    /** PlaceholderAPI에서 능력치보다 먼저 쓰인 이름 (%shktown_&lt;id&gt;% 충돌 방지). health는 VitalRules가 막는다. */
    private static final java.util.Set<String> RESERVED = java.util.Set.of("xp", "status", "setting", "slaughter", "ui", "buff");

    private static VitalRules vital(String id, ConfigurationSection vital) {
        if (RESERVED.contains(id)) {
            throw new IllegalArgumentException("vitals.yml 능력치 ID로 쓸 수 없는 이름: " + id + " (플레이스홀더 " + RESERVED + "와 겹침)");
        }
        if (vital == null) {
            throw new IllegalArgumentException("vitals.yml vitals." + id + "가 항목이 아닙니다");
        }
        var work = new EnumMap<Work, Double>(Work.class);
        var workSection = vital.getConfigurationSection("decay.work");
        if (workSection != null) {
            for (var key : workSection.getKeys(false)) {
                Work kind;
                try {
                    kind = Work.valueOf(key.toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException error) {
                    throw new IllegalArgumentException("vitals.yml vitals." + id + ".decay.work에 모르는 작업: " + key
                            + " (node, fishing, farming, slaughter)");
                }
                work.put(kind, workSection.getDouble(key));
            }
        }
        var restore = new LinkedHashMap<String, Integer>();
        var restoreSection = vital.getConfigurationSection("restore");
        if (restoreSection != null) {
            for (var key : restoreSection.getKeys(false)) {
                restore.put(key, restoreSection.getInt(key));
            }
        }
        var empty = new VitalRules.Empty(vital.getDouble("empty.speed", 0), vital.getBoolean("empty.block-sprint", false),
                vital.getBoolean("empty.block-work", false));
        return new VitalRules(id, vital.getString("name", id), vital.getInt("max", 100), vital.getDouble("decay.per-minute", 0),
                vital.getDouble("decay.sprint-per-second", 0), work, vital.getInt("low", 0), empty, restore);
    }
}
