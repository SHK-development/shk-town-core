package kr.shkworld.shktown.config.vitals;

import kr.shkworld.shktown.core.vitals.BuffEffect;
import kr.shkworld.shktown.core.vitals.DecayAction;
import kr.shkworld.shktown.core.vitals.DecayStep;
import kr.shkworld.shktown.core.vitals.VitalRules;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 배포 기본 vitals.yml이 읽히고 확정값(요리 기획 3.다 고기 구이)이 들어 있는지, 잘못된 설정을 거부하는지. */
class VitalsConfigTest {
    private static VitalsConfig shipped() throws IOException {
        return VitalsConfig.load(YamlConfiguration.loadConfiguration(
                Files.newBufferedReader(Path.of("src/main/resources/vitals.yml"), StandardCharsets.UTF_8)));
    }

    @Test
    void shippedFileHasHungerAndThirstOnTheSamePath() throws IOException {
        var config = shipped();
        assertEquals(List.of("hunger", "thirst"), config.vitals().stream().map(v -> v.id()).toList());
        var hunger = config.vitals().get(0);
        var thirst = config.vitals().get(1);
        // D-032: 구운 고기는 cooking.yml이 정한다 (vitals.yml에 두면 요리 섭취 효과에서 빠진다)
        assertEquals(0, hunger.restore("shktown:slaughter_cooked_chicken"));
        assertEquals(0, hunger.restore("shktown:facility_water"), "생수는 배고픔을 채우지 않는다");
        assertEquals(35, thirst.restore("shktown:facility_water"), "생수는 목마름을 35 채운다 (COOK-REQ-030 확정)");
        // D-026(개발자 결정 2026-12-18): 0이면 달리기만 막고 걷기 속도·생활 작업은 그대로
        assertEquals(new VitalRules.Empty(0, true, false), hunger.empty());
        assertEquals(hunger.empty(), thirst.empty(), "목마름 0일 때 효과는 배고픔과 같게 (개발자 지시 2026-12-16)");
        assertEquals(List.of("shk_vitals_hud"), config.huds(), "체력·능력치·버프를 상시 HUD 하나로 (UI/UX 2026-12-22)");
        var wood = config.buffs().get("extra_wood_60");
        assertEquals("wood", wood.icon());
        assertEquals(BuffEffect.EXTRA_WOOD, wood.effect());
        assertEquals(6, wood.value());
        assertNull(config.buffs().get("repair_3").effect(), "수리는 표시만 (COOK-REQ-046)");
    }

    /** VITAL-REQ-008·009: 배고픔·목마름 감소표가 기획서 12-17판 그대로 들어 있다. */
    @Test
    void shippedDecayTableFollowsThePlanning() throws IOException {
        var config = shipped();
        var hunger = config.vitals().get(0);
        var thirst = config.vitals().get(1);
        assertEquals(new DecayStep(60, 1), hunger.step(DecayAction.TIME).orElseThrow(), "60초마다 -1");
        assertEquals(new DecayStep(45, 1), thirst.step(DecayAction.TIME).orElseThrow(), "45초마다 -1");
        assertEquals(new DecayStep(100, 1), hunger.step(DecayAction.SPRINT).orElseThrow());
        assertEquals(new DecayStep(100, 2), thirst.step(DecayAction.SPRINT).orElseThrow());
        assertEquals(new DecayStep(50, 1), hunger.step(DecayAction.SWIM).orElseThrow());
        assertEquals(new DecayStep(50, 2), thirst.step(DecayAction.SWIM).orElseThrow());
        for (var rule : config.vitals()) {
            assertEquals(new DecayStep(30, 1), rule.step(DecayAction.JUMP).orElseThrow(), rule.id());
            assertEquals(new DecayStep(10, 1), rule.step(DecayAction.MELEE).orElseThrow(), rule.id());
            assertEquals(new DecayStep(10, 1), rule.step(DecayAction.WOODCUTTING).orElseThrow(), rule.id());
            assertEquals(new DecayStep(10, 1), rule.step(DecayAction.MINING).orElseThrow(), rule.id());
            assertEquals(new DecayStep(10, 1), rule.step(DecayAction.FISHING).orElseThrow(), rule.id());
            assertEquals(new DecayStep(10, 1), rule.step(DecayAction.FARMING).orElseThrow(), rule.id());
        }
        assertTrue(config.pause().tutorial(), "튜토리얼 중 정지는 기본 켬 (VITAL-REQ-010)");
        assertEquals("shktown.vitals.pause", config.pause().permission(), "[임시] 운영·시험용 정지 권한");
        assertTrue(config.pause().worlds().isEmpty());
    }

    /** 8.2-② 충돌: 걷기 속도 -30%와 작업 불가는 각각 설정으로 끌 수 있다 (VITAL-REQ-012). */
    @Test
    void zeroEffectsAreSwitchableByConfig() {
        var yaml = new YamlConfiguration();
        yaml.set("vitals.hunger.empty.speed", 0);
        yaml.set("vitals.hunger.empty.block-sprint", true);
        yaml.set("vitals.hunger.empty.block-work", false);
        var empty = VitalsConfig.load(yaml).vitals().getFirst().empty();
        assertEquals(0, empty.speed());
        assertTrue(empty.blockSprint());
        assertFalse(empty.blockWork());
    }

    @Test
    void pauseCanBeConfiguredAndOldDecayKeysAreRejected() {
        var yaml = new YamlConfiguration();
        yaml.set("pause.permission", " ");
        yaml.set("pause.worlds", List.of("tutorial"));
        var pause = VitalsConfig.load(yaml).pause();
        assertEquals("", pause.permission(), "빈 문자열은 사용 안 함");
        assertEquals(java.util.Set.of("tutorial"), pause.worlds());
        assertTrue(pause.tutorial(), "pause.tutorial을 적지 않으면 켠다");
        yaml.set("pause.tutorial", false);
        assertFalse(VitalsConfig.load(yaml).pause().tutorial(), "설정으로 끌 수 있다");

        var old = new YamlConfiguration();
        old.set("vitals.hunger.decay.per-minute", 0.5);
        assertThrows(IllegalArgumentException.class, () -> VitalsConfig.load(old), "옛 형식을 조용히 무시하지 않는다");
        var missing = new YamlConfiguration();
        missing.set("vitals.hunger.decay.time.per", 60);
        assertThrows(IllegalArgumentException.class, () -> VitalsConfig.load(missing), "amount가 없다");
        var fraction = new YamlConfiguration();
        fraction.set("vitals.hunger.decay.time.per", 60);
        fraction.set("vitals.hunger.decay.time.amount", 0.5);
        assertThrows(IllegalArgumentException.class, () -> VitalsConfig.load(fraction), "감소량은 정수");
        var zero = new YamlConfiguration();
        zero.set("vitals.hunger.decay.time.per", 0);
        zero.set("vitals.hunger.decay.time.amount", 1);
        assertThrows(IllegalArgumentException.class, () -> VitalsConfig.load(zero), "단위 0");
    }

    @Test
    void rejectsReservedIdsAndUnknownWork() {
        var reserved = new YamlConfiguration();
        reserved.set("vitals.xp.max", 100);
        assertThrows(IllegalArgumentException.class, () -> VitalsConfig.load(reserved), "%shktown_xp_*%와 겹친다");
        var work = new YamlConfiguration();
        work.set("vitals.hunger.decay.gather.per", 1.0);   // 옛 합산 키: 벌목·채광·낚시로 나뉘었다
        work.set("vitals.hunger.decay.gather.amount", 1);
        assertThrows(IllegalArgumentException.class, () -> VitalsConfig.load(work));
        var buff = new YamlConfiguration();
        buff.set("buffs.speed_1.label", "x");
        assertThrows(IllegalArgumentException.class, () -> VitalsConfig.load(buff), "아이콘 키가 없다");
    }

    @Test
    void newVitalCanBeAddedByConfigOnly() {
        var yaml = new YamlConfiguration();
        yaml.set("vitals.stamina.name", "기력");
        yaml.set("vitals.stamina.decay.time.per", 30);
        yaml.set("vitals.stamina.decay.time.amount", 1);
        var config = VitalsConfig.load(yaml);
        assertEquals("stamina", config.vitals().getFirst().id());
        assertEquals(100, config.vitals().getFirst().max(), "최대치 기본값 100");
        assertEquals(new DecayStep(30, 1), config.vitals().getFirst().step(DecayAction.TIME).orElseThrow());
        assertTrue(config.vitals().getFirst().step(DecayAction.JUMP).isEmpty());
        assertFalse(config.vitals().getFirst().empty().blockWork(), "효과를 적지 않으면 0이어도 막지 않는다");
    }

    @Test
    void buffCapsAreOptionalAndValidated() throws IOException {
        var yaml = new YamlConfiguration();
        assertTrue(VitalsConfig.load(yaml).buffCaps().isEmpty(), "적지 않으면 상한 없음");
        yaml.set("buff-caps.worktime_wood", 50);
        assertEquals(java.util.Map.of(BuffEffect.WORKTIME_WOOD, 50.0), VitalsConfig.load(yaml).buffCaps());
        yaml.set("buff-caps.worktime_wood", "많이");
        assertThrows(IllegalArgumentException.class, () -> VitalsConfig.load(yaml));
        yaml.set("buff-caps.worktime_wood", null);
        yaml.set("buff-caps.no_such_effect", 5);
        assertThrows(IllegalArgumentException.class, () -> VitalsConfig.load(yaml));
    }
}
