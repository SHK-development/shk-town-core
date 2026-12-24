package kr.shkworld.shktown.config.vitals;

import kr.shkworld.shktown.core.vitals.BuffEffect;
import kr.shkworld.shktown.core.vitals.BuffKind;
import kr.shkworld.shktown.core.vitals.DecayAction;
import kr.shkworld.shktown.core.vitals.DecayStep;
import kr.shkworld.shktown.core.vitals.VitalRules;
import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * vitals.yml (POLICIES-POL-089): 능력치 목록(설정 순서)과 버프 표시 정보. 잘못된 값은 예외로 알린다 (기동 로그).
 *
 * @param vitals    능력치 규칙, 설정 순서
 * @param buffs     버프 종류 ID → 표시 정보
 * @param huds      Core가 플레이어마다 켜고 끄는 BetterHud 상시 HUD (체력·능력치와 버프 칸)
 * @param pause     감소를 멈추는 조건 (VITAL-REQ-010)
 * @param buffList  본인 인벤토리의 제작 결과 칸에 켜진 버프 목록을 보일지
 * @param buffCaps  효과별 합계 상한. 없는 효과는 상한 없음
 */
public record VitalsConfig(List<VitalRules> vitals, Map<String, BuffKind> buffs, List<String> huds, Pause pause,
                           boolean buffList, Map<BuffEffect, Double> buffCaps) {
    /**
     * 감소 정지 조건. 창작·관전 모드와 오프라인(접속 중이 아님)은 늘 멈춘다. 잠수 알바·기절·교도소 수감 중에는 멈추지 않는다.
     *
     * @param tutorial   튜토리얼을 마치기 전에는 감소하지 않는다 (VITAL-REQ-010). 마침 여부는 튜토리얼 완료 때 주는 생활 라이센스로 안다
     * @param permission [임시] 이 권한을 가진 플레이어는 감소하지 않는다 (빈 문자열이면 사용 안 함)
     * @param worlds     [임시] 이 월드에 있는 동안 감소하지 않는다
     */
    public record Pause(boolean tutorial, String permission, Set<String> worlds) {
        public Pause {
            permission = permission == null ? "" : permission.trim();
            worlds = Set.copyOf(worlds);
        }
    }

    public VitalsConfig {
        vitals = List.copyOf(vitals);
        buffs = Collections.unmodifiableMap(new LinkedHashMap<>(buffs));
        huds = List.copyOf(huds);
        Objects.requireNonNull(pause, "pause");
        buffCaps = Map.copyOf(buffCaps);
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
                    effect = effect(effectName, "vitals.yml buffs." + key + ".effect를");
                }
                buffs.put(key, new BuffKind(key, label, icon, effect, buffSection.getDouble(key + ".value")));
            }
        }
        var huds = config.isList("huds") ? config.getStringList("huds") : List.of("shk_vitals_hud");
        var pause = new Pause(config.getBoolean("pause.tutorial", true), config.getString("pause.permission", ""), Set.copyOf(config.getStringList("pause.worlds")));
        return new VitalsConfig(vitals, buffs, huds.stream().filter(hud -> !hud.isBlank()).distinct().toList(), pause,
                config.getBoolean("buff-list", true), caps(config));
    }

    private static BuffEffect effect(String name, String where) {
        try {
            return BuffEffect.valueOf(name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException(where + " 알 수 없습니다: " + name);
        }
    }

    private static Map<BuffEffect, Double> caps(ConfigurationSection config) {
        var caps = new EnumMap<BuffEffect, Double>(BuffEffect.class);
        var section = config.getConfigurationSection("buff-caps");
        if (section != null) {
            for (var key : section.getKeys(false)) {
                double cap = section.getDouble(key, -1);
                if (cap < 0) {
                    throw new IllegalArgumentException("vitals.yml buff-caps." + key + "는 0 이상의 숫자여야 합니다: " + section.get(key));
                }
                caps.put(effect(key, "vitals.yml buff-caps의 효과를"), cap);
            }
        }
        return caps;
    }

    /** PlaceholderAPI에서 능력치보다 먼저 쓰인 이름 (%shktown_&lt;id&gt;% 충돌 방지). health는 VitalRules가 막는다. */
    private static final java.util.Set<String> RESERVED = java.util.Set.of("xp", "status", "setting", "slaughter", "ui", "buff");

    private static final String ACTION_KEYS = java.util.Arrays.stream(DecayAction.values()).map(DecayAction::key)
            .collect(java.util.stream.Collectors.joining(", "));

    private static VitalRules vital(String id, ConfigurationSection vital) {
        if (RESERVED.contains(id)) {
            throw new IllegalArgumentException("vitals.yml 능력치 ID로 쓸 수 없는 이름: " + id + " (플레이스홀더 " + RESERVED + "와 겹침)");
        }
        if (vital == null) {
            throw new IllegalArgumentException("vitals.yml vitals." + id + "가 항목이 아닙니다");
        }
        var decay = new EnumMap<DecayAction, DecayStep>(DecayAction.class);
        var decaySection = vital.getConfigurationSection("decay");
        if (decaySection != null) {
            for (var key : decaySection.getKeys(false)) {
                var action = DecayAction.of(key).orElseThrow(() -> new IllegalArgumentException("vitals.yml vitals." + id
                        + ".decay에 모르는 행동: " + key + " (" + ACTION_KEYS + "). 옛 형식(per-minute·sprint-per-second·work)이면 "
                        + "행동별 per·amount로 바꾸세요"));
                var step = decaySection.getConfigurationSection(key);
                if (step == null || !step.contains("per") || !step.contains("amount")
                        || !step.getKeys(false).equals(Set.of("per", "amount"))) {
                    throw new IllegalArgumentException("vitals.yml vitals." + id + ".decay." + key
                            + "는 per(" + action.unit() + ")와 amount(정수) 둘만 적어야 합니다");
                }
                if (step.getDouble("amount") != Math.rint(step.getDouble("amount"))) {
                    throw new IllegalArgumentException("vitals.yml vitals." + id + ".decay." + key + ".amount는 정수여야 합니다: "
                            + step.get("amount"));
                }
                decay.put(action, new DecayStep(step.getDouble("per"), (int) step.getDouble("amount")));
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
        return new VitalRules(id, vital.getString("name", id), vital.getInt("max", 100), decay, vital.getInt("low", 0), empty, restore);
    }
}
