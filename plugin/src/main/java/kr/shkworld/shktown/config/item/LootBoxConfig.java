package kr.shkworld.shktown.config.item;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.random.RandomGenerator;
import kr.shkworld.shktown.core.equipment.Weighted;
import org.bukkit.configuration.ConfigurationSection;

/**
 * loot-boxes.yml: 우클릭으로 여는 상자의 내용물.
 *
 * @param boxes 상자 아이템 ID → 내용물. 내용물이 없는 상자는 여기에 없고 열리지 않는다
 */
public record LootBoxConfig(Map<String, Box> boxes) {
    /** 나오는 것 한 가지. */
    public record Prize(String item, int amount) {
        public Prize {
            if (item == null || !item.matches("[a-z0-9_]+:[a-z0-9_/]+") || amount < 1) {
                throw new IllegalArgumentException("아이템 ID와 1개 이상의 수량이 필요합니다: " + item + " x" + amount);
            }
        }
    }

    /** @param draws 뽑는 횟수 */
    public record Box(int draws, Weighted<Prize> table) {
        /** 아이템 ID → 개수. 같은 것이 여러 번 나오면 합친다. */
        public Map<String, Integer> open(RandomGenerator random) {
            var result = new LinkedHashMap<String, Integer>();
            for (int i = 0; i < draws; i++) {
                var prize = table.roll(random);
                result.merge(prize.item(), prize.amount(), Integer::sum);
            }
            return result;
        }
    }

    /** 창 한 줄에 보여 줄 수 있는 가짓수. */
    private static final int MAX_DRAWS = 7;

    public static LootBoxConfig load(ConfigurationSection yaml) {
        var boxes = new TreeMap<String, Box>();
        var section = yaml.getConfigurationSection("boxes");
        if (section != null) {
            for (var id : section.getKeys(false)) {
                var at = "loot-boxes.yml boxes." + id;
                var box = section.getConfigurationSection(id);
                if (box == null) {
                    throw new IllegalArgumentException(at + ": draws와 items가 필요합니다");
                }
                var rows = box.getMapList("items");
                if (rows.isEmpty()) {
                    continue;
                }
                int draws = box.getInt("draws", 1);
                if (draws < 1 || draws > MAX_DRAWS) {
                    throw new IllegalArgumentException(at + ".draws: 1~" + MAX_DRAWS + "이어야 합니다: " + draws);
                }
                try {
                    var table = new LinkedHashMap<Prize, Double>();
                    for (var row : rows) {
                        var amount = row.containsKey("amount") ? (Number) row.get("amount") : 1;
                        var prize = new Prize(String.valueOf(row.get("item")), amount.intValue());
                        if (table.put(prize, ((Number) row.get("percent")).doubleValue()) != null) {
                            throw new IllegalArgumentException("같은 줄이 두 번 있습니다: " + prize);
                        }
                    }
                    boxes.put(id, new Box(draws, new Weighted<>(table)));
                } catch (IllegalArgumentException | ClassCastException | NullPointerException error) {
                    throw new IllegalArgumentException(at + ".items: " + error.getMessage(), error);
                }
            }
        }
        return new LootBoxConfig(Map.copyOf(boxes));
    }
}
