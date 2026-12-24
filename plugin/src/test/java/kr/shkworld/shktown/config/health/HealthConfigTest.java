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
        var regen = rules.regen();
        assertEquals(java.util.List.of("hunger", "thirst"), regen.vitals(), "VITAL-REQ-004: 배고픔·목마름 둘 다");
        assertEquals(80, regen.minVital());
        assertEquals(30, regen.cap(), 1e-9);
        assertEquals(1, regen.amount(), 1e-9);
        assertEquals(10, regen.intervalSeconds());
        assertEquals(100, rules.reviveHealth(), "VITAL-REQ-002: 병원 부활 체력 100");
        var weapons = rules.weapons();
        assertEquals(0.5, weapons.intervalSeconds(), "VITAL-REQ-001: 공격 간격 0.5초");
        assertEquals(java.util.Map.ofEntries(java.util.Map.entry("fist", 1.0), java.util.Map.entry("axe", 5.0),
                java.util.Map.entry("sickle", 5.0), java.util.Map.entry("pickaxe", 5.0), java.util.Map.entry("fishing_rod", 5.0),
                java.util.Map.entry("slaughter_knife", 10.0), java.util.Map.entry("dagger", 20.0), java.util.Map.entry("bow", 10.0),
                java.util.Map.entry("pistol", 8.0), java.util.Map.entry("heavy_pistol", 15.0), java.util.Map.entry("baton", 25.0),
                java.util.Map.entry("taser", 0.0)), weapons.damage());
        assertEquals(5, rules.damageScale(), "damage-scale은 바꾸지 않는다");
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
        assertEquals("", shipped().fallbackHospitalWorld(), "대체 병원 월드는 기본으로 쓰지 않는다");
        assertEquals("", HealthConfig.load(new YamlConfiguration()).fallbackHospitalWorld(), "키가 없어도 기본값으로 동작");
        assertEquals(0, new java.math.BigDecimal("5").compareTo(shipped().penaltyPercent()), "사망 페널티 [임시] 5%");
    }

    @Test
    void emergencyCallStaysAllowedWhenTheSiteFileHasNoCommandList() {
        assertEquals(java.util.Set.of("119", "shkvitals"), HealthConfig.load(new YamlConfiguration()).faintCommands());
        var yaml = new YamlConfiguration();
        yaml.set("faint.allowed-commands", java.util.List.of(" SHKvitals "));
        assertEquals(java.util.Set.of("shkvitals"), HealthConfig.load(yaml).faintCommands());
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
        assertEquals(java.util.List.of("hospital", "hospital_2"),
                config.navEntries().stream().map(entry -> entry.get("id")).toList(), "병원마다 내비 목적지 하나");
        assertEquals("병원", config.navEntries().getFirst().get("name"), "이름을 적지 않으면 병원");
        yaml.set("death.hospital-name", "상어중앙병원");
        assertEquals("상어중앙병원", HealthConfig.load(yaml).navEntries().getFirst().get("name"));
        yaml.set("death.fallback-hospital-world", " island_main ");
        assertEquals("island_main", HealthConfig.load(yaml).fallbackHospitalWorld(), "앞뒤 공백은 지운다");
    }

    @Test
    void hospitalWorldsAreLogicalNames() {
        var yaml = new YamlConfiguration();
        yaml.set("death.hospitals", java.util.List.of("city,1,2,3", "world_raw,4,5,6"));
        yaml.set("death.fallback-hospital-world", "city");
        var names = java.util.Map.of("city", "world");
        var config = HealthConfig.load(yaml, name -> names.getOrDefault(name, name));
        assertEquals("world", config.hospitals().get(0).world(), "논리 이름 city → 실제 world (POL-102)");
        assertEquals("world_raw", config.hospitals().get(1).world(), "worlds에 없으면 실제 이름으로 본다");
        assertEquals("world", config.fallbackHospitalWorld());
    }

    @Test
    void bloodSplashesOnHitsAndFallsOnly() throws IOException {
        var blood = shipped().blood();
        assertEquals(java.util.Set.of("entity_attack", "entity_sweep_attack", "projectile", "entity_explosion", "block_explosion", "fall"),
                blood.causes());
        assertEquals(5, blood.intervalTicks(), "0.25초");
        assertEquals(0, HealthConfig.load(new YamlConfiguration()).blood().count("fall", 20), "설정이 없으면 끈다");
        var yaml = new YamlConfiguration();
        yaml.set("blood.enabled", true);
        yaml.set("blood.causes", java.util.List.of("falling"));
        assertThrows(IllegalArgumentException.class, () -> HealthConfig.load(yaml));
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
        var oldRegen = new YamlConfiguration();
        oldRegen.set("natural-regen.per-second", 0.2);
        assertThrows(IllegalArgumentException.class, () -> HealthConfig.load(oldRegen), "옛 형식을 조용히 무시하지 않는다");
        var badWeapon = new YamlConfiguration();
        badWeapon.set("weapon-damage.axe", -1);
        assertThrows(IllegalArgumentException.class, () -> HealthConfig.load(badWeapon));
        var revive = new YamlConfiguration();
        revive.set("death.revive-health", 0);
        assertThrows(IllegalArgumentException.class, () -> HealthConfig.load(revive));
    }
}
