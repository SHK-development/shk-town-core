package kr.shkworld.shktown.config.vitals;

import kr.shkworld.shktown.core.vitals.BuffEffect;
import kr.shkworld.shktown.core.vitals.Work;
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
        assertEquals(12, hunger.restore("shktown:slaughter_cooked_chicken"));
        assertEquals(15, hunger.restore("shktown:slaughter_cooked_pork"));
        assertEquals(18, hunger.restore("shktown:slaughter_cooked_beef"));
        assertEquals(0, hunger.restore("shktown:facility_water"), "생수는 배고픔을 채우지 않는다");
        assertTrue(thirst.restore("shktown:facility_water") > 0, "생수는 목마름을 채운다");
        assertTrue(hunger.empty().blockWork() && hunger.empty().blockSprint() && hunger.empty().speed() < 0);
        assertEquals(hunger.empty(), thirst.empty(), "목마름 0일 때 효과는 배고픔과 같게 (개발자 지시 2026-12-16)");
        assertTrue(hunger.cost(Work.SLAUGHTER) > 0);
        assertEquals(List.of("shk_vitals", "shk_buff"), config.popups(), "UI/UX 2026-12-16: 한 줄 팝업과 버프 칸");
        var wood = config.buffs().get("extra_wood_60");
        assertEquals("wood", wood.icon());
        assertEquals(BuffEffect.EXTRA_WOOD, wood.effect());
        assertEquals(6, wood.value());
        assertNull(config.buffs().get("repair_3").effect(), "수리는 표시만 (COOK-REQ-046)");
    }

    @Test
    void rejectsReservedIdsAndUnknownWork() {
        var reserved = new YamlConfiguration();
        reserved.set("vitals.xp.max", 100);
        assertThrows(IllegalArgumentException.class, () -> VitalsConfig.load(reserved), "%shktown_xp_*%와 겹친다");
        var work = new YamlConfiguration();
        work.set("vitals.hunger.decay.work.mining", 1.0);
        assertThrows(IllegalArgumentException.class, () -> VitalsConfig.load(work));
        var buff = new YamlConfiguration();
        buff.set("buffs.speed_1.label", "x");
        assertThrows(IllegalArgumentException.class, () -> VitalsConfig.load(buff), "아이콘 키가 없다");
    }

    @Test
    void newVitalCanBeAddedByConfigOnly() {
        var yaml = new YamlConfiguration();
        yaml.set("vitals.stamina.name", "기력");
        yaml.set("vitals.stamina.decay.per-minute", 1.0);
        var config = VitalsConfig.load(yaml);
        assertEquals("stamina", config.vitals().getFirst().id());
        assertEquals(100, config.vitals().getFirst().max(), "최대치 기본값 100");
        assertFalse(config.vitals().getFirst().empty().blockWork(), "효과를 적지 않으면 0이어도 막지 않는다");
    }
}
