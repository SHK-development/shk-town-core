package kr.shkworld.shktown.config.civil;

import kr.shkworld.shktown.core.civil.PoliceRules;
import kr.shkworld.shktown.core.civil.PoliceTools;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** civil-service.yml {@code police} 구역 (CIVIL-REQ-025·027·028·029): 기본 파일의 값과 잘못된 설정 거절. */
class CivilPoliceConfigTest {
    private static YamlConfiguration defaults() throws Exception {
        try (var in = Objects.requireNonNull(CivilPoliceConfigTest.class.getClassLoader()
                .getResourceAsStream("civil-service.yml"))) {
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    @Test
    void theShippedFileHasTheSameValuesAsTheBuiltInDefaults() throws Exception {
        assertEquals(PoliceRules.defaults(), CivilConfig.police(defaults()));
        assertEquals(PoliceRules.defaults(), CivilConfig.police(new YamlConfiguration()), "구역이 없어도 같다");
    }

    @Test
    void theShippedToolValuesAreTheBuiltInDefaults() throws Exception {
        assertEquals(PoliceTools.defaults(), CivilConfig.policeTools(defaults()));
        assertEquals(PoliceTools.defaults(), CivilConfig.policeTools(new YamlConfiguration()), "구역이 없어도 같다");
        var yaml = defaults();
        yaml.set("police.tools.taser.range", 0);
        assertThrows(IllegalArgumentException.class, () -> CivilConfig.policeTools(yaml));
    }

    @Test
    void valuesCanBeChangedInTheConfig() {
        var yaml = new YamlConfiguration();
        yaml.set("police.sprint.seconds", 5);
        yaml.set("police.sprint.cooldown-seconds", 60);
        yaml.set("police.sprint.taps", 3);
        yaml.set("police.sprint.tap-window-ms", 800);
        yaml.set("police.system-crime.min-on-duty", 4);
        yaml.set("police.emergency-armory.max-grade", 2);
        yaml.set("police.equipment.items", List.of("shktown:police_pistol"));
        yaml.set("police.equipment.armories", List.of("police_armory"));
        yaml.set("police.equipment.kick-chief", false);
        yaml.set("police.clock-at-hq", false);
        var police = CivilConfig.police(yaml);
        assertEquals(new PoliceRules.Sprint("speed", 1, 5, 60, 3, 800), police.sprint());
        assertEquals(4, police.systemCrime().minOnDuty());
        assertEquals(2, police.emergencyArmory().maxGrade());
        assertEquals(Set.of("shktown:police_pistol"), police.equipment().items());
        assertEquals(List.of("police_armory"), police.equipment().armories());
        assertEquals(false, police.equipment().kickChief());
        assertEquals(false, police.clockAtHq());
    }

    @Test
    void equipmentIsAddedToThePoliceOffDutyRemovalButAChiefKeepsIt() throws Exception {
        var yaml = defaults();
        yaml.set("police.equipment.items", List.of("shktown:police_pistol"));
        var duty = CivilConfig.parse(yaml).agency("police").orElseThrow().duty().orElseThrow();
        assertEquals(List.of("shktown:police_radio", "shktown:police_pistol"), duty.itemsToRemove(false));
        assertEquals(List.of("shktown:police_radio"), duty.itemsToRemove(true));
        var medical = CivilConfig.parse(yaml).agency("medical").orElseThrow().duty().orElseThrow();
        assertTrue(medical.headKeptItems().containsAll(medical.offDutyItems()), "의료청은 기존 규칙 그대로");
    }

    @Test
    void withoutEquipmentOnlyTheRadioIsRemoved() throws Exception {
        var yaml = defaults();
        yaml.set("police.equipment.items", List.of());
        var duty = CivilConfig.parse(yaml).agency("police").orElseThrow().duty().orElseThrow();
        assertEquals(List.of("shktown:police_radio"), duty.itemsToRemove(false));
        assertEquals(List.of("shktown:police_radio"), duty.itemsToRemove(true), "청장도 무전기는 퇴근하면 회수");
    }

    @Test
    void badValuesAreRejected() {
        var yaml = new YamlConfiguration();
        yaml.set("police.sprint.taps", 1);
        assertThrows(IllegalArgumentException.class, () -> CivilConfig.police(yaml));
        var badKey = new YamlConfiguration();
        badKey.set("police.equipment.armories", List.of("Bad Key"));
        assertThrows(IllegalArgumentException.class, () -> CivilConfig.police(badKey));
    }

    @Test
    void theShippedGearListMatchesTheMenuAndThePriceTable() throws Exception {
        // 목적: 메뉴(shk-police-gear) 단추의 장비 ID 12개와 기획서 3장 바 d 가격이 기본 파일과 어긋나지 않게 한다.
        var warnings = new java.util.ArrayList<String>();
        var gear = CivilConfig.policeGear(defaults(), warnings);
        assertTrue(warnings.isEmpty(), warnings.toString());
        var prices = new java.util.LinkedHashMap<String, Long>();
        gear.items().values().forEach(item -> prices.put(item.id(), item.price().isPresent() ? item.price().getAsLong() : -1L));
        assertEquals(java.util.Map.ofEntries(java.util.Map.entry("handcuff", 1_000L), java.util.Map.entry("stun", 5_000L),
                java.util.Map.entry("taser", 5_000L), java.util.Map.entry("taser_cart", 3_000L),
                java.util.Map.entry("baton", 3_000L), java.util.Map.entry("pistol", 5_000L),
                java.util.Map.entry("pistol_ammo", 500L), java.util.Map.entry("heavy", 15_000L),
                java.util.Map.entry("heavy_ammo", 1_000L), java.util.Map.entry("uniform", 20_000L),
                java.util.Map.entry("vest", 200_000L), java.util.Map.entry("shield", -1L)), prices);
        assertEquals(30, gear.items().get("pistol_ammo").amount());
        assertEquals(30, gear.items().get("heavy_ammo").amount());
        // 가격이 있는 장비는 모두 지급할 경찰 아이템이 있다 (방패만 구매 불가)
        for (var item : gear.items().values()) {
            assertTrue(!item.items().isEmpty() && item.items().stream().allMatch(id -> id.startsWith("shktown:police_")),
                    item.id() + " -> " + item.items());
        }
        assertEquals(5, gear.items().get("uniform").total(), "제복 한 세트는 5개");
        assertEquals(Set.of("shield"), gear.items().values().stream().filter(item -> !item.forSale())
                .map(item -> item.id()).collect(java.util.stream.Collectors.toSet()));
        assertTrue(CivilConfig.policeGear(new YamlConfiguration(), warnings).items().isEmpty(), "구역이 없으면 장비 없음");
    }
}
