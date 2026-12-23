package kr.shkworld.shktown.config.equipment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Random;
import java.util.stream.Collectors;
import kr.shkworld.shktown.config.item.LootBoxConfig;
import kr.shkworld.shktown.core.equipment.EquipCategory;
import kr.shkworld.shktown.core.vitals.BuffEffect;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/** 배포하는 enchant-mod.yml과 loot-boxes.yml. 원문 표와의 한 줄 대조는 tools/content/enchant_mod.py check가 한다. */
class EnchantModConfigTest {
    private static YamlConfiguration yaml(String file) throws Exception {
        try (var reader = Files.newBufferedReader(Path.of("src/main/resources", file), StandardCharsets.UTF_8)) {
            return YamlConfiguration.loadConfiguration(reader);
        }
    }

    @Test
    void bundledListHasEveryRowOfThePlan() throws Exception {
        var config = EnchantModConfig.load(yaml("enchant-mod.yml"));
        assertEquals(26, config.enchants().size());
        assertEquals(64, config.enchants().values().stream().mapToInt(enchant -> enchant.maxGrade()).sum());
        assertEquals(160, config.mods().size());
        assertEquals(5, config.books().size());
        assertEquals(3, config.packs().size());
        assertEquals("10000/5000 100000/50000", config.fee(1).amount() + "/" + config.fee(1).treasury() + " "
                + config.fee(4).amount() + "/" + config.fee(4).treasury());
    }

    /** 개조서 기획서 1장: 의류는 상의, 겉옷, 하의, 신발만 개조한다. */
    @Test
    void clothingModsAreOnlyForTheFourPlannedSlots() throws Exception {
        var slots = java.util.EnumSet.noneOf(kr.shkworld.shktown.core.equipment.EquipSlot.class);
        for (var mod : EnchantModConfig.load(yaml("enchant-mod.yml")).mods().values()) {
            mod.targets().stream().map(kr.shkworld.shktown.core.equipment.ModTarget::slot).filter(java.util.Objects::nonNull).forEach(slots::add);
        }
        assertEquals(java.util.EnumSet.of(kr.shkworld.shktown.core.equipment.EquipSlot.TOP, kr.shkworld.shktown.core.equipment.EquipSlot.OUTER,
                kr.shkworld.shktown.core.equipment.EquipSlot.LEGS, kr.shkworld.shktown.core.equipment.EquipSlot.FEET), slots);
    }

    @Test
    void theSameNameInOnePackIsStillTwoDifferentMods() throws Exception {
        var pack = EnchantModConfig.load(yaml("enchant-mod.yml")).packs().get("shktown:mod_pack_2");
        var random = new Random(3);
        var calm = new HashSet<java.util.Set<BuffEffect>>();
        for (int i = 0; i < 20_000; i++) {
            var mod = pack.roll(random);
            if (mod.name().equals("잔잔한")) {
                calm.add(mod.buffs().keySet());
            }
        }
        assertEquals(2, calm.size(), calm.toString());
        assertTrue(calm.stream().anyMatch(effects -> effects.contains(BuffEffect.SWIM_SPEED)), calm.toString());
    }

    @Test
    void rolledValuesStayInTheirRowAndOpenedBooksKeepTheirCategory() throws Exception {
        var config = EnchantModConfig.load(yaml("enchant-mod.yml"));
        var random = new Random(5);
        for (var mod : config.mods().values()) {
            var option = mod.roll(random);
            assertEquals(mod.buffs().keySet(), option.buffs().keySet(), mod.id());
            mod.buffs().forEach((effect, range) -> {
                double value = option.buffs().get(effect);
                assertTrue(value >= range.min().doubleValue() && value <= range.max().doubleValue(), mod.id() + " " + effect + " " + value);
            });
            assertFalse(mod.name().isBlank());
            assertEquals(mod.name(), config.modName(option).orElseThrow());
        }
        for (var entry : config.books().entrySet()) {
            var categories = new HashSet<EquipCategory>();
            for (int i = 0; i < 500; i++) {
                categories.add(entry.getValue().categories().roll(random));
            }
            assertEquals(entry.getKey().endsWith("_5") ? java.util.Set.of(EquipCategory.HANDHELD)
                    : java.util.Set.of(EquipCategory.CLOTHING, EquipCategory.ACCESSORY), categories, entry.getKey());
        }
    }

    @Test
    void boxesOnlyGiveTheEnchantAndModItems() throws Exception {
        var config = EnchantModConfig.load(yaml("enchant-mod.yml"));
        var known = new HashSet<>(config.books().keySet());
        known.addAll(config.packs().keySet());
        known.add(config.items().booster());
        known.add(config.items().repairProtection());
        known.add(config.items().durabilityProtection());
        var boxes = LootBoxConfig.load(yaml("loot-boxes.yml")).boxes();
        assertEquals(6, boxes.size());
        var random = new Random(7);
        for (var box : boxes.values()) {
            for (int i = 0; i < 300; i++) {
                assertEquals(java.util.Set.of(), box.open(random).keySet().stream().filter(item -> !known.contains(item))
                        .collect(Collectors.toSet()));
            }
        }
    }

    @Test
    void anEmptyBoxIsNotOpenedAndAWrongTotalNamesTheBox() {
        var empty = new YamlConfiguration();
        empty.set("boxes.a:b.items", java.util.List.of());
        assertTrue(LootBoxConfig.load(empty).boxes().isEmpty());
        var wrong = new YamlConfiguration();
        wrong.set("boxes.a:b.items", java.util.List.of(java.util.Map.of("item", "a:c", "percent", 90)));
        var error = assertThrows(IllegalArgumentException.class, () -> LootBoxConfig.load(wrong));
        assertTrue(error.getMessage().contains("boxes.a:b"), error.getMessage());
    }
}
