package kr.shkworld.shktown.config.equipment;

import kr.shkworld.shktown.core.equipment.EquipCategory;
import kr.shkworld.shktown.core.equipment.EquipSlot;
import kr.shkworld.shktown.core.vitals.BuffEffect;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EquipmentConfigTest {
    private static final String SERVICES = """
            services:
              clothing: {fee: 3000, premium-fee: 2000, treasury: 1500, success-rate: 60, wear-rate: 10}
              accessory: {fee: 5500, premium-fee: 4500, treasury: 2750, success-rate: 60, wear-rate: 20}
            """;

    private static EquipmentConfig load(String text) {
        return EquipmentConfig.load(YamlConfiguration.loadConfiguration(new StringReader(text + SERVICES)));
    }

    @Test
    void bundledFileHasTheConfirmedFeesAndOnlyPoliceItems() throws Exception {
        try (var reader = Files.newBufferedReader(Path.of("src/main/resources/equipment.yml"), StandardCharsets.UTF_8)) {
            var config = EquipmentConfig.load(YamlConfiguration.loadConfiguration(reader));
            var clothing = config.services().get(EquipCategory.CLOTHING);
            var accessory = config.services().get(EquipCategory.ACCESSORY);
            assertEquals("3000/2000/1500 5500/4500/2750", clothing.fee(false) + "/" + clothing.fee(true) + "/" + clothing.treasury()
                    + " " + accessory.fee(false) + "/" + accessory.fee(true) + "/" + accessory.treasury());
            assertTrue(config.enchants().isEmpty() && config.mods().isEmpty());
            var police = YamlConfiguration.loadConfiguration(Path.of("src/main/resources/civil-service.yml").toFile())
                    .getStringList("police.equipment.items");
            assertEquals(java.util.Set.copyOf(police), config.items().keySet(), "퇴근할 때 사라지는 목록과 같다");
            config.items().values().forEach(item -> assertEquals(java.util.Map.of(BuffEffect.MAX_HEALTH, 5.0), item.buffs(), item.itemId()));
        }
    }

    @Test
    void optionsKeepTheRolledValueInsideTheRange() {
        var config = load("""
                enchants:
                  tough: {name: '튼튼', item: 'shktown:a', category: clothing, buffs: {max_health: 3~5, speed: 0.01}}
                mods:
                  light: {name: '가벼움', item: 'shktown:b', slots: [feet, legs], buffs: {speed: 0.01~0.03}}
                """);
        var option = config.enchants().get("tough").roll(new Random(1));
        assertEquals("tough", option.id());
        assertTrue(java.util.Set.of(3.0, 4.0, 5.0).contains(option.buffs().get(BuffEffect.MAX_HEALTH)), option.toString());
        assertEquals(0.01, option.buffs().get(BuffEffect.SPEED));
        assertEquals(EnumSet.of(EquipSlot.FEET, EquipSlot.LEGS), config.mods().get("light").slots());
    }

    @Test
    void lookIsReadPerItemAndUnknownItemsHaveNone() {
        var config = load("items: {'shktown:coat': {slots: [outer], category: clothing, look: coat_1, covers-top: true}}\n");
        assertEquals(new EquipmentConfig.Look("coat_1", true), config.look("shktown:coat"));
        assertEquals(EquipmentConfig.Look.NONE, config.look("minecraft:diamond_helmet"));
        assertEquals(2_500, config.lookPrice());
    }

    @Test
    void mistakesNameTheEntry() {
        for (var wrong : Map.of(
                "items: {'shktown:x': {slots: [eyes], category: clothing, buffs: {max_health: 3~5}}}\n", "items.shktown:x.buffs",
                "items: {'shktown:x': {slots: [tail], category: clothing}}\n", "items.shktown:x.slots",
                "items: {'shktown:x': {slots: [eyes], category: clothing, look: 'a.b'}}\n", "items.shktown:x.look",
                "enchants: {e: {category: clothing, buffs: {}}}\n", "enchants.e.item",
                "mods: {m: {item: 'a:b', slots: [eyes], buffs: {max_health: 많이}}}\n", "mods.m.buffs.max_health").entrySet()) {
            var error = assertThrows(IllegalArgumentException.class, () -> load(wrong.getKey()));
            assertTrue(error.getMessage().contains(wrong.getValue()), error.getMessage());
        }
    }
}
