package kr.shkworld.shktown.config.medical;

import kr.shkworld.shktown.core.medical.MedicalFees;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.File;

import static org.junit.jupiter.api.Assertions.*;

/** 기본 medical.yml이 기획서 초안 값으로 읽힌다 (medical.md MEDICAL-REQ-006·009~011). */
class MedicalConfigTest {
    @Test
    void bundledFileMatchesDraftDesign() {
        var config = MedicalConfig.parse(YamlConfiguration.loadConfiguration(new File("src/main/resources/medical.yml")));
        assertEquals("medical", config.agency());
        assertEquals(MedicalFees.DRAFT, config.fees());
        assertEquals(30_000, config.rejectCooldownMillis());
        assertEquals(10_000, config.rescueMillis());
        assertEquals(20, config.rescueHealthPercent());
        assertEquals("shktown:civil_aed", config.aedItem(), "Graphics: 기존 AED 재사용");
    }

    @Test
    void invalidValuesAreRejected() {
        var yaml = new YamlConfiguration();
        yaml.set("rescue.health-percent", 0);
        assertThrows(IllegalArgumentException.class, () -> MedicalConfig.parse(yaml));
        var share = new YamlConfiguration();
        share.set("fees.rescue-medic-share", 40_000);
        assertThrows(IllegalArgumentException.class, () -> MedicalConfig.parse(share), "구급대원 몫이 비용보다 크다");
    }
}
