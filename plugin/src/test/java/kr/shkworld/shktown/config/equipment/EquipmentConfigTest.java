package kr.shkworld.shktown.config.equipment;

import kr.shkworld.shktown.core.equipment.EquipCategory;
import kr.shkworld.shktown.core.equipment.HandheldKind;
import kr.shkworld.shktown.core.vitals.BuffEffect;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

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
    void bundledFileHasTheConfirmedFeesAndOnlyPoliceAndTestItems() throws Exception {
        try (var reader = Files.newBufferedReader(Path.of("src/main/resources/equipment.yml"), StandardCharsets.UTF_8)) {
            var config = EquipmentConfig.load(YamlConfiguration.loadConfiguration(reader));
            var clothing = config.services().get(EquipCategory.CLOTHING);
            var accessory = config.services().get(EquipCategory.ACCESSORY);
            assertEquals("3000/2000/1500 5500/4500/2750", clothing.fee(false) + "/" + clothing.fee(true) + "/" + clothing.treasury()
                    + " " + accessory.fee(false) + "/" + accessory.fee(true) + "/" + accessory.treasury());
            var police = YamlConfiguration.loadConfiguration(Path.of("src/main/resources/civil-service.yml").toFile())
                    .getStringList("police.equipment.items").stream()
                    .filter(id -> id.equals("shktown:police_body_armor") || id.startsWith("shktown:police_uniform_")).toList();
            assertEquals(6, police.size());
            assertTrue(config.items().keySet().containsAll(police));
            config.items().values().forEach(item -> assertEquals(police.contains(item.itemId())
                    ? Map.of(BuffEffect.MAX_HEALTH, 5.0) : Map.of(), item.buffs(), item.itemId()));
            assertTrue(config.items().keySet().stream().allMatch(id -> police.contains(id) || id.startsWith("shktown:test_wear_")));
        }
    }

    @Test
    void bundledHandheldsAreLivingToolsWithTheClothingFees() throws Exception {
        try (var reader = Files.newBufferedReader(Path.of("src/main/resources/equipment.yml"), StandardCharsets.UTF_8)) {
            var config = EquipmentConfig.load(YamlConfiguration.loadConfiguration(reader));
            assertEquals(HandheldKind.PICKAXE, config.handhelds().get("shktown:mining_pickaxe_d").handheld());
            assertEquals(HandheldKind.MELEE, config.handhelds().get("shktown:slaughter_knife").handheld());
            assertEquals(HandheldKind.MELEE, config.handhelds().get("shktown:crafting_dagger").handheld());
            assertTrue(config.handhelds().keySet().stream().noneMatch(id -> id.startsWith("shktown:police_")));
            assertEquals(5, config.handheldWear());
            assertEquals(config.services().get(EquipCategory.CLOTHING), config.services().get(EquipCategory.HANDHELD));
        }
    }

    @Test
    void openPresetsAreThreeUnlessSetAndStayWithinTheNumbers() {
        assertEquals(3, load("").openPresets());
        assertEquals(1, load("open-presets: 1\n").openPresets());
        for (int wrong : new int[] {0, 10}) {
            var error = assertThrows(IllegalArgumentException.class, () -> load("open-presets: " + wrong + "\n"));
            assertTrue(error.getMessage().contains("open-presets"), error.getMessage());
        }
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
                "handhelds: {hammer: ['shktown:x']}\n", "hammer",
                "handhelds: {axe: ['shktown:x'], rod: ['shktown:x']}\n", "shktown:x",
                "items: {'shktown:x': {slots: [tail], category: clothing}}\n", "items.shktown:x.slots",
                "items: {'shktown:x': {slots: [eyes], category: clothing, look: 'a.b'}}\n", "items.shktown:x.look").entrySet()) {
            var error = assertThrows(IllegalArgumentException.class, () -> load(wrong.getKey()));
            assertTrue(error.getMessage().contains(wrong.getValue()), error.getMessage());
        }
    }
}
