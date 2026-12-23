package kr.shkworld.shktown.config.item;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import kr.shkworld.shktown.core.license.LicenseType;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/** 배포하는 loot-boxes.yml이 기획서와 한 줄씩 같은지 본다 (LIFEBOX-REQ-002). */
class LootBoxConfigTest {
    /** 기획서 "[확률] 생활 상자"의 여섯 시트를 번호 순서대로 옮긴 것: 품목 수량 확률(%), 또는 money 금액 1 확률(%). */
    private static final String PLAN = """
            logging_box:
                mining_garnet 1 0.5, mining_opal 1 0.5, mining_topaz 1 0.5, fishing_aquamarine 1 0.5,
                fishing_ambergris 1 0.5, fishing_pearl 1 0.5, theft_cash_small 1 1, mod_pack_3 1 1, enchant_book_5 1 1,
                logging_manual 1 2, mod_booster 5 2, logging_mushroom 1 2, logging_sapling 10 5, money 30000 1 5,
                logging_apple 10 10, money 10000 1 10, logging_sapling 5 15, logging_sapling 3 18, logging_apple 5 25
            mining_box:
                logging_amber 1 0.5, logging_jet 1 0.5, logging_petrified_wood 1 0.5, fishing_aquamarine 1 0.5,
                fishing_ambergris 1 0.5, fishing_pearl 1 0.5, theft_cash_small 1 1, mod_pack_1 1 1, enchant_book_5 1 1,
                mining_manual 1 2, mod_booster 5 2, mining_amethyst 1 2, mining_sulfur 20 5, money 30000 1 5,
                mining_sulfur 15 10, money 10000 1 10, mining_sulfur 10 15, mining_sulfur 8 18, mining_sulfur 5 25
            fishing_box:
                logging_amber 1 0.5, logging_jet 1 0.5, logging_petrified_wood 1 0.5, mining_garnet 1 0.5,
                mining_opal 1 0.5, mining_topaz 1 0.5, theft_cash_small 1 1, mod_pack_2 1 1, enchant_book_5 1 1,
                fishing_manual 1 2, mod_booster 5 2, fishing_shrimp 25 2, fishing_clam 20 5, money 30000 1 5,
                fishing_shrimp 15 10, money 10000 1 10, fishing_clam 10 15, fishing_clam 5 18, fishing_shrimp 10 25
            logging_rare_box:
                logging_truck_key 1 0.01, logging_backpack 1 0.45, repair_protection 1 0.54, mining_garnet 1 1,
                mining_opal 1 1, mining_topaz 1 1, fishing_aquamarine 1 1, fishing_ambergris 1 1, fishing_pearl 1 1,
                logging_rare_manual 1 1, theft_cash_medium 1 1, enchant_book_1 1 1, enchant_book_2 1 1, enchant_book_3 1 1,
                enchant_book_4 1 1, mod_pack_1 1 2, logging_manual 1 3, mod_booster 5 3, theft_cash_small 1 3,
                logging_mushroom 1 3, logging_sapling 20 3, logging_box 3 5, logging_apple 20 5, money 50000 1 6,
                logging_sapling 15 7, logging_sapling 10 10, logging_apple 10 10, logging_sapling 5 12, logging_box 2 15
            mining_rare_box:
                mining_truck_key 1 0.01, mining_backpack 1 0.45, repair_protection 1 0.54, logging_amber 1 1,
                logging_jet 1 1, logging_petrified_wood 1 1, fishing_aquamarine 1 1, fishing_ambergris 1 1,
                fishing_pearl 1 1, mining_rare_manual 1 1, theft_cash_medium 1 1, enchant_book_1 1 1, enchant_book_2 1 1,
                enchant_book_3 1 1, enchant_book_4 1 1, mod_pack_2 1 2, mining_manual 1 3, mod_booster 5 3,
                theft_cash_small 1 3, mining_amethyst 1 3, mining_sulfur 40 3, mining_box 3 5, mining_sulfur 30 5,
                money 50000 1 6, mining_sulfur 25 7, mining_sulfur 20 10, mining_sulfur 15 10, mining_sulfur 10 12,
                mining_box 2 15
            fishing_rare_box:
                fishing_truck_key 1 0.01, fishing_backpack 1 0.45, repair_protection 1 0.54, logging_amber 1 1,
                logging_jet 1 1, logging_petrified_wood 1 1, mining_garnet 1 1, mining_opal 1 1, mining_topaz 1 1,
                fishing_rare_manual 1 1, theft_cash_medium 1 1, enchant_book_1 1 1, enchant_book_2 1 1, enchant_book_3 1 1,
                enchant_book_4 1 1, mod_pack_3 1 2, fishing_manual 1 3, mod_booster 5 3, theft_cash_small 1 3,
                fishing_shrimp 40 3, fishing_clam 40 3, fishing_box 3 5, fishing_shrimp 30 5, money 50000 1 6,
                fishing_clam 30 7, fishing_clam 20 10, fishing_shrimp 20 10, fishing_clam 10 12, fishing_box 2 15
            """;

    private static LootBoxConfig bundled() throws Exception {
        try (var reader = Files.newBufferedReader(Path.of("src/main/resources/loot-boxes.yml"), StandardCharsets.UTF_8)) {
            return LootBoxConfig.load(YamlConfiguration.loadConfiguration(reader));
        }
    }

    @SafeVarargs
    private static YamlConfiguration box(Map<String, ?>... rows) {
        var yaml = new YamlConfiguration();
        yaml.set("boxes.a:b.items", List.of(rows));
        return yaml;
    }

    @Test
    void everyRowMatchesThePlan() throws Exception {
        var plan = new LinkedHashMap<String, String>();
        for (var sheet : PLAN.split("\n(?=\\S)")) {
            var parts = sheet.split(":", 2);
            plan.put("shktown:" + parts[0], parts[1].strip().replaceAll("\\s+", " "));
        }
        var actual = bundled().boxes().entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, entry ->
                entry.getValue().table().chances().entrySet().stream().map(row -> {
                    var prize = row.getKey();
                    return (prize.item() == null ? "money " + prize.money() + " 1" : prize.item().replace("shktown:", "") + " " + prize.amount())
                            + " " + BigDecimal.valueOf(row.getValue()).stripTrailingZeros().toPlainString();
                }).collect(Collectors.joining(", "))));
        assertEquals(6, plan.size());
        assertEquals(plan, actual);
        assertEquals(List.of(19, 29), actual.values().stream().map(rows -> rows.split(", ").length).distinct().sorted().toList());
    }

    /** LIFEBOX-REQ-003: 20개씩 쌓이면 유황 40개에 두 칸이 필요하다. */
    @Test
    void theLargestBundleDecidesTheFreeSlots() throws Exception {
        var boxes = bundled().boxes();
        assertEquals(1, boxes.get("shktown:logging_box").slots(item -> 20));
        assertEquals(2, boxes.get("shktown:fishing_box").slots(item -> 20)); // 새우 25개
        assertEquals(2, boxes.get("shktown:mining_rare_box").slots(item -> 20));
        assertEquals(1, boxes.get("shktown:mining_rare_box").slots(item -> 64));
        assertEquals(0, LootBoxConfig.load(box(Map.of("money", 10_000, "percent", 100))).boxes().get("a:b").slots(item -> 1));
    }

    /** LIFEBOX-REQ-005, 008: 상자에서 나오는 새 물품은 모두 쓰는 방법이 정해져 있다. */
    @Test
    void manualsAndLockedItemsAreTheOnesTheBoxesGive() throws Exception {
        var config = bundled();
        for (var job : Map.of("logging", LicenseType.WOODCUTTING, "mining", LicenseType.MINING, "fishing", LicenseType.FISHING).entrySet()) {
            var id = "shktown:" + job.getKey();
            assertEquals(new LootBoxConfig.Manual(job.getValue(), 100), config.manuals().get(id + "_manual"));
            assertEquals(new LootBoxConfig.Manual(job.getValue(), 300), config.manuals().get(id + "_rare_manual"));
            assertTrue(config.locked().containsAll(List.of(id + "_backpack", id + "_truck_key")));
        }
        assertEquals(6, config.manuals().size());
        assertEquals(6, config.locked().size());
    }

    @Test
    void anEmptyBoxIsNotOpenedAndAWrongTableNamesTheBox() {
        assertTrue(LootBoxConfig.load(box()).boxes().isEmpty());
        for (var wrong : List.of(
                box(Map.of("item", "a:c", "percent", 90)),
                box(Map.of("item", "a:c", "money", 100, "percent", 100)),
                box(Map.of("percent", 100)),
                box(Map.of("item", "a:c", "percent", 50), Map.of("item", "a:c", "percent", 50)))) {
            var error = assertThrows(IllegalArgumentException.class, () -> LootBoxConfig.load(wrong));
            assertTrue(error.getMessage().contains("boxes.a:b"), error.getMessage());
        }
        var manual = new YamlConfiguration();
        manual.set("manuals.a:m.license", "smelting");
        manual.set("manuals.a:m.experience", 100);
        assertFalse(assertThrows(IllegalArgumentException.class, () -> LootBoxConfig.load(manual)).getMessage().isBlank());
    }
}
