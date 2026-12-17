package kr.shkworld.shktown.config.health;

import kr.shkworld.shktown.core.health.HealRule;
import kr.shkworld.shktown.core.health.HealingKind;
import kr.shkworld.shktown.core.health.HealingRules;
import org.bukkit.configuration.file.YamlConfiguration;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * healing.yml: 치료 아이템 연결과 사용 시간 (VITAL-REQ-005~007). 회복량·상한은 health.yml {@code heals:}의 {@link HealRule}을
 * 그대로 쓰고, 여기서는 그 키마다 CraftEngine 아이템 ID와 사용 시간을 붙인다. 잘못된 값은 예외로 알린다 (기동 로그).
 *
 * @param rules   치료 규칙 (기본 최대 체력·종류)
 * @param itemIds 종류 이름 → CraftEngine 아이템 ID
 * @param slow      사용 중 이동속도 감소 비율 (0 초과 1 미만)
 * @param medicOnly 출근한 구급대원만 쓸 수 있는 종류 이름 ({@code medic-only: true})
 */
public record HealingConfig(HealingRules rules, Map<String, String> itemIds, double slow, Set<String> medicOnly) {
    public HealingConfig {
        itemIds = Map.copyOf(itemIds);
        medicOnly = Set.copyOf(medicOnly);
    }

    /** 손에 든 아이템 ID에 해당하는 치료 종류. 치료 아이템이 아니면 비어 있다. */
    public Optional<String> kindOf(String itemId) {
        for (var entry : itemIds.entrySet()) {
            if (entry.getValue().equals(itemId)) {
                return Optional.of(entry.getKey());
            }
        }
        return Optional.empty();
    }

    /**
     * @param heals   health.yml {@code heals:} (키가 healing.yml {@code items:}의 키와 같아야 한다)
     * @param baseMax 기본 최대 체력 (health.yml max). 지속 회복 상한(70%)의 기준
     */
    public static HealingConfig load(YamlConfiguration yaml, Map<String, HealRule> heals, int baseMax) {
        double slow = yaml.getDouble("use-slow", 0.7);
        if (!(slow > 0 && slow < 1)) {
            throw new IllegalArgumentException("healing.yml use-slow는 0보다 크고 1보다 작아야 합니다: " + slow);
        }
        var section = yaml.getConfigurationSection("items");
        if (section == null || section.getKeys(false).isEmpty()) {
            throw new IllegalArgumentException("healing.yml items가 비었습니다.");
        }
        var kinds = new LinkedHashMap<String, HealingKind>();
        var itemIds = new LinkedHashMap<String, String>();
        var owners = new HashMap<String, String>();
        var medicOnly = new HashSet<String>();
        for (var name : section.getKeys(false)) {
            var rule = heals.get(name);
            if (rule == null) {
                throw new IllegalArgumentException("healing.yml items." + name + ": health.yml heals에 없는 회복 수단입니다.");
            }
            var itemId = section.getString(name + ".item", "");
            if (itemId.isBlank()) {
                throw new IllegalArgumentException("healing.yml items." + name + ".item이 비었습니다.");
            }
            var other = owners.put(itemId, name);
            if (other != null) {
                throw new IllegalArgumentException("healing.yml: 아이템 " + itemId + "이(가) " + other + "와 " + name + "에 겹칩니다.");
            }
            double seconds = section.getDouble(name + ".use-seconds", -1);
            if (!(seconds > 0)) {
                throw new IllegalArgumentException("healing.yml items." + name + ".use-seconds는 0보다 커야 합니다.");
            }
            kinds.put(name, new HealingKind(name, rule, seconds));
            itemIds.put(name, itemId);
            if (section.getBoolean(name + ".medic-only", false)) {
                medicOnly.add(name);
            }
        }
        return new HealingConfig(new HealingRules(baseMax, kinds), itemIds, slow, medicOnly);
    }
}
