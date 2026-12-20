package kr.shkworld.shktown.config.workbench;

import kr.shkworld.shktown.core.workbench.BenchSlots;
import org.bukkit.configuration.ConfigurationSection;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 요리 조리대 화면 설정 ({@code workbench.yml}의 {@code cooking-benches}, COOK-REQ-011·012). 어느 조리대가 어떤 화면을 쓰는지와
 * 석탄·그릇 아이템을 정한다. 이 목록에 없는 조리대는 기존 작업대 화면을 쓴다. 칸 수와 놓을 수 있는 재료는 그 조리대 레시피에서
 * 계산하므로 여기에 적지 않는다.
 *
 * <pre>
 * cooking-benches:
 *   coal-item: 'shktown:mining_coal'
 *   bowl-item: 'shktown:crafting_ceramic_bowl'
 *   stations:
 *     cooking_oven: furnace     # 재료·석탄·진행·결과 칸 (COOK-REQ-011)
 *     cooking_stove: assembly   # 메인·곁들임·그릇 → 완성 세트와 돌려받는 그릇 (COOK-REQ-012)
 * </pre>
 */
public record BenchConfig(String coalItem, String bowlItem, Map<String, BenchSlots.Kind> stations) {
    public static final String SECTION = "cooking-benches";
    public static final BenchConfig NONE = new BenchConfig("", "", Map.of());

    public BenchConfig {
        stations = Map.copyOf(stations);
    }

    public Optional<BenchSlots.Kind> kind(String stationId) {
        return Optional.ofNullable(stations.get(stationId));
    }

    /**
     * @throws IllegalArgumentException 화면 종류가 잘못됐거나 석탄·그릇 아이템이 없을 때
     */
    public static BenchConfig load(ConfigurationSection yaml) {
        var section = yaml.getConfigurationSection(SECTION);
        if (section == null) {
            return NONE;
        }
        var coal = section.getString("coal-item", "");
        var bowl = section.getString("bowl-item", "");
        if (coal.isBlank() || bowl.isBlank()) {
            throw new IllegalArgumentException(SECTION + ".coal-item·bowl-item이 필요합니다");
        }
        var stations = new LinkedHashMap<String, BenchSlots.Kind>();
        var list = section.getConfigurationSection("stations");
        if (list != null) {
            for (var id : list.getKeys(false)) {
                var name = list.getString(id, "");
                try {
                    stations.put(id, BenchSlots.Kind.valueOf(name.trim().toUpperCase(java.util.Locale.ROOT)));
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException(SECTION + ".stations." + id + ": 화면 종류는 furnace 또는 assembly여야 합니다: " + name);
                }
            }
        }
        return new BenchConfig(coal, bowl, stations);
    }
}
