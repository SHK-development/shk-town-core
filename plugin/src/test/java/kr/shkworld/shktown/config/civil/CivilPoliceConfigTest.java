package kr.shkworld.shktown.config.civil;

import kr.shkworld.shktown.core.civil.PoliceRules;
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
        var police = CivilConfig.police(yaml);
        assertEquals(new PoliceRules.Sprint("speed", 1, 5, 60, 3, 800), police.sprint());
        assertEquals(4, police.systemCrime().minOnDuty());
        assertEquals(2, police.emergencyArmory().maxGrade());
        assertEquals(Set.of("shktown:police_pistol"), police.equipment().items());
        assertEquals(List.of("police_armory"), police.equipment().armories());
        assertEquals(false, police.equipment().kickChief());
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
    void withoutEquipmentThePoliceRemovalIsUnchanged() throws Exception {
        var duty = CivilConfig.parse(defaults()).agency("police").orElseThrow().duty().orElseThrow();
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
}
