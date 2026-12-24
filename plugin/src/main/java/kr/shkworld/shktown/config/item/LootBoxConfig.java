package kr.shkworld.shktown.config.item;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.ToIntFunction;
import kr.shkworld.shktown.core.equipment.Weighted;
import kr.shkworld.shktown.core.license.LicenseCategory;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.living.fishing.Stacks;
import org.bukkit.configuration.ConfigurationSection;

/**
 * loot-boxes.yml: 우클릭으로 여는 생활 상자와, 상자에서 나오는 수련서 (life-box.md).
 *
 * @param boxes   상자 아이템 ID → 내용물. 내용물이 없는 상자는 여기에 없고 열리지 않는다
 * @param manuals 수련서 아이템 ID → 오르는 경험치
 * @param locked  아직 기능이 없는 아이템 ID (배낭, 트럭 차키)
 */
public record LootBoxConfig(Map<String, Box> boxes, Map<String, Manual> manuals, Set<String> locked) {
    /**
     * 나오는 것 한 가지: 물품이거나 돈(현금 아이템)이다.
     *
     * @param item  아이템 ID. 돈이면 null
     * @param money 현금 아이템의 금액(원). 물품이면 0
     */
    public record Prize(String item, int amount, long money) {
        public Prize {
            if (money == 0 ? !itemId(item) || amount < 1 : item != null || money < 0) {
                throw new IllegalArgumentException("아이템 ID와 1개 이상의 수량, 또는 1원 이상의 money가 필요합니다: "
                        + item + " x" + amount + ", " + money + "원");
            }
        }
    }

    public record Box(Weighted<Prize> table) {
        /** 나올 수 있는 가장 큰 묶음을 받는 데 필요한 빈칸 (LIFEBOX-REQ-003). maxStack은 아이템 ID의 한 칸 최대 개수. */
        public int slots(ToIntFunction<String> maxStack) {
            return table.chances().keySet().stream()
                    .mapToInt(prize -> prize.item() == null ? 1
                            : Stacks.split(prize.amount(), Math.max(1, maxStack.applyAsInt(prize.item()))).size())
                    .max().orElse(0);
        }
    }

    public record Manual(LicenseType license, int experience) {
        public Manual {
            if (license.getCategory() != LicenseCategory.LIFE || experience < 1) {
                throw new IllegalArgumentException("생활 라이센스와 1 이상의 experience가 필요합니다: " + license.getId() + ", " + experience);
            }
        }
    }

    private static boolean itemId(String id) {
        return id != null && id.matches("[a-z0-9_]+:[a-z0-9_/]+");
    }

    public static LootBoxConfig load(ConfigurationSection yaml) {
        var boxes = new TreeMap<String, Box>();
        read(yaml, "boxes", (id, section) -> {
            var rows = section.getMapList("items");
            if (rows.isEmpty()) {
                return;
            }
            var table = new LinkedHashMap<Prize, Double>();
            for (var row : rows) {
                var item = row.get("item");
                var amount = row.containsKey("amount") ? (Number) row.get("amount") : 1;
                var money = row.containsKey("money") ? (Number) row.get("money") : 0;
                var prize = new Prize(item == null ? null : item.toString(), amount.intValue(), money.longValue());
                if (table.put(prize, ((Number) row.get("percent")).doubleValue()) != null) {
                    throw new IllegalArgumentException("같은 줄이 두 번 있습니다: " + prize);
                }
            }
            boxes.put(id, new Box(new Weighted<>(table)));
        });
        var manuals = new TreeMap<String, Manual>();
        read(yaml, "manuals", (id, section) -> manuals.put(id, new Manual(LicenseType.byId(section.getString("license", ""))
                .orElseThrow(() -> new IllegalArgumentException("모르는 license입니다: " + section.getString("license"))),
                section.getInt("experience"))));
        return new LootBoxConfig(Map.copyOf(boxes), Map.copyOf(manuals), Set.copyOf(yaml.getStringList("locked-items")));
    }

    private interface Entry {
        void read(String id, ConfigurationSection section);
    }

    private static void read(ConfigurationSection yaml, String name, Entry entry) {
        var parent = yaml.getConfigurationSection(name);
        if (parent == null) {
            return;
        }
        for (var id : parent.getKeys(false)) {
            var at = "loot-boxes.yml " + name + "." + id;
            var section = parent.getConfigurationSection(id);
            if (section == null) {
                throw new IllegalArgumentException(at + ": 내용이 필요합니다");
            }
            try {
                entry.read(id, section);
            } catch (IllegalArgumentException | ClassCastException | NullPointerException error) {
                throw new IllegalArgumentException(at + ": " + error.getMessage(), error);
            }
        }
    }
}
