package kr.shkworld.shktown.config.cooking;

import kr.shkworld.shktown.core.workbench.Recipe;
import org.bukkit.configuration.ConfigurationSection;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 요리 추가 획득(COOK-REQ-044)의 대상 분류와 추가분 계산. cooking.yml 최상위 {@code extra-cooking}에서 읽는다.
 * 완성 음식만 대상이고 정식(스토브)·음료(믹서기)·중간 가공(도마·믹싱볼 및 냄비·프라이팬의 가공 레시피)은 대상이 아니다.
 *
 * @param stations      추가 획득 대상 조리대 ID (오븐·프라이팬·냄비)
 * @param minSuccessXp  성공 경험치가 이 값 이상인 레시피만 완성 음식으로 본다 (중간 가공은 1, 완성 음식은 2, COOK-REQ-022)
 * @param extraInputs   추가분에 1개씩 더 쓰는 재료 ID (석탄·빈 그릇). 레시피 재료에 없는 것은 쓰지 않는다
 */
public record ExtraCooking(Set<String> stations, int minSuccessXp, Set<String> extraInputs) {
    /** 추가 획득이 없는 설정 (extra-cooking 섹션 없음). */
    public static final ExtraCooking NONE = new ExtraCooking(Set.of(), Integer.MAX_VALUE, Set.of());

    /**
     * 추가 1회분. {@code inputs}는 추가분에 쓰는 재료(없으면 기본 산출만), {@code outputs}는 같은 음식 1개씩.
     */
    public record Batch(Map<String, Integer> inputs, Map<String, Integer> outputs) {}

    public ExtraCooking {
        stations = Set.copyOf(stations);
        extraInputs = Set.copyOf(extraInputs);
    }

    /** 이 레시피(조리대 {@code station})가 완성 음식이면 추가 1회분. 완성 음식이 아니면 비어 있다. */
    public Optional<Batch> batch(Recipe recipe, String station) {
        if (!stations.contains(station) || recipe.successXp() < minSuccessXp) {
            return Optional.empty();
        }
        var inputs = new LinkedHashMap<String, Integer>();
        recipe.inputs().keySet().stream().filter(extraInputs::contains).forEach(id -> inputs.put(id, 1));
        var outputs = new LinkedHashMap<String, Integer>();
        recipe.outputs().keySet().forEach(id -> outputs.put(id, 1));
        return Optional.of(new Batch(Map.copyOf(inputs), Map.copyOf(outputs)));
    }

    static ExtraCooking load(ConfigurationSection section) {
        if (section == null) {
            return NONE;
        }
        int minXp = kr.shkworld.shktown.config.ConfigInts.optional(section, "min-success-xp", 2);
        if (minXp < 0) {
            throw new IllegalArgumentException("extra-cooking.min-success-xp는 0 이상이어야 합니다.");
        }
        return new ExtraCooking(new LinkedHashSet<>(section.getStringList("stations")), minXp,
                new LinkedHashSet<>(section.getStringList("extra-inputs")));
    }
}
