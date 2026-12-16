package kr.shkworld.shktown.config.health;

import kr.shkworld.shktown.core.health.HealthRules.FaintBlock;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** health.yml: 정리표·의료대원 기획서 값, 기절 중 제한 항목별 끔, 잘못된 값 거부. */
class HealthConfigTest {
    private static HealthConfig shipped() throws IOException {
        return HealthConfig.load(YamlConfiguration.loadConfiguration(
                Files.newBufferedReader(Path.of("src/main/resources/health.yml"), StandardCharsets.UTF_8)));
    }

    @Test
    void shippedValuesFollowTheSheetsAndMedicPlan() throws IOException {
        var rules = shipped().rules();
        assertEquals(100, rules.max());
        assertEquals(30, rules.regen().cap(rules.max()), 1e-9, "배고픔 가득일 때 30%까지");
        assertEquals("hunger", rules.regenVital());
        assertEquals(20, rules.faint().health(), "정리표 C5 기절 체력");
        assertEquals(10 * 60_000, rules.faint().withMedicsMillis());
        assertEquals(5 * 60_000, rules.faint().withoutMedicsMillis());
        assertEquals(60_000, rules.faint().minGraceMillis());
        assertEquals(EnumSet.allOf(FaintBlock.class), EnumSet.copyOf(rules.faintBlocks()));
        assertEquals(70, rules.heals().get("bandage").cap(100), 1e-9);
        assertEquals(40, rules.heals().get("first_aid_kit").total());
        assertEquals(100, rules.heals().get("syringe").cap(100), 1e-9);
        assertTrue(rules.heals().get("ems_syringe").total() < 0, "119 주사기는 부족한 체력 전부");
        assertTrue(shipped().hospitals().isEmpty());
        assertEquals(0, new java.math.BigDecimal("5").compareTo(shipped().penaltyPercent()), "사망 페널티 [임시] 5%");
    }

    @Test
    void faintBlocksCanBeTurnedOffOneByOne() {
        var yaml = new YamlConfiguration();
        yaml.set("faint.block.chat", true);
        yaml.set("faint.block.move", false);
        yaml.set("faint.block.item-use", true);
        yaml.set("death.hospitals", java.util.List.of("world,10.5,64,-3", "town,0,70,0,90,0"));
        var config = HealthConfig.load(yaml);
        assertEquals(EnumSet.of(FaintBlock.CHAT, FaintBlock.ITEM_USE), EnumSet.copyOf(config.rules().faintBlocks()));
        assertEquals(new HealthConfig.Spot("world", 10.5, 64, -3, 0, 0), config.hospitals().get(0));
        assertEquals(90f, config.hospitals().get(1).yaw());
    }

    @Test
    void rejectsUnknownBlockAndBadHospital() {
        var unknown = new YamlConfiguration();
        unknown.set("faint.block.fly", true);
        assertThrows(IllegalArgumentException.class, () -> HealthConfig.load(unknown));
        var penalty = new YamlConfiguration();
        penalty.set("death.penalty-percent", 101);
        assertThrows(IllegalArgumentException.class, () -> HealthConfig.load(penalty));
        var hospital = new YamlConfiguration();
        hospital.set("death.hospitals", java.util.List.of("world,1,2"));
        assertThrows(IllegalArgumentException.class, () -> HealthConfig.load(hospital));
        var revive = new YamlConfiguration();
        revive.set("death.revive-health", 0);
        assertThrows(IllegalArgumentException.class, () -> HealthConfig.load(revive));
    }
}
