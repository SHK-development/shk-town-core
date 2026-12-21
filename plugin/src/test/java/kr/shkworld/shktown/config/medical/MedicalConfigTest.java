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
        assertEquals(java.util.List.of("shkui open shk-ems-offer {player}"), config.treatment().offerCommands(),
                "POL-115: 치료 제안 때 환자에게 UI shk-ems-offer 화면을 연다");
    }

    /** 근무복 이동속도 대상은 119 창고에서 파는 근무복 8종과 같다 (기획서 다.⑤, 수치 [임시]). */
    @Test
    void uniformSpeedCoversTheEightStoreUniforms() {
        var yaml = YamlConfiguration.loadConfiguration(new File("src/main/resources/medical.yml"));
        var uniform = MedicalConfig.parse(yaml).uniform();
        var sold = new java.util.HashSet<String>();
        var products = yaml.getConfigurationSection("store.products");
        for (var key : products.getKeys(false)) {
            var item = products.getString(key + ".item");
            if (item.startsWith("shktown:medical_uniform_")) {
                sold.add(item);
            }
        }
        assertEquals(8, sold.size());
        assertEquals(sold, uniform.items());
        assertTrue(uniform.active());
        assertEquals(0.0, uniform.bonus(0), "안 입으면 효과 없음");
        assertTrue(uniform.bonus(4) > uniform.bonus(1), "많이 입을수록 빠르다");
    }

    @Test
    void allZeroSpeedsTurnUniformOff() {
        // 운영자가 효과를 끄는 방법: 서버 파일은 JAR 기본값을 물려받아 절을 지워도 켜지므로 값을 0으로 둔다.
        var yaml = YamlConfiguration.loadConfiguration(new File("src/main/resources/medical.yml"));
        yaml.set("uniform.speed-by-pieces", java.util.List.of(0.0, 0.0, 0.0, 0.0, 0.0));
        assertFalse(MedicalConfig.parse(yaml).uniform().active());
    }

    @Test
    void missingUniformSectionWithoutDefaultsMeansNoEffect() {
        var yaml = YamlConfiguration.loadConfiguration(new File("src/main/resources/medical.yml"));
        yaml.set("uniform", null);
        assertFalse(MedicalConfig.parse(yaml).uniform().active());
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
