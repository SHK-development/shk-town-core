package kr.shkworld.shktown.config.combat;

import kr.shkworld.shktown.core.combat.MeleeRules;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MeleeRulesTest {
    private static MeleeRules rules() throws IOException {
        var yaml = new YamlConfiguration();
        try (var in = new InputStreamReader(MeleeRulesTest.class.getResourceAsStream("/config.yml"), StandardCharsets.UTF_8)) {
            yaml.load(in);
        } catch (org.bukkit.configuration.InvalidConfigurationException error) {
            throw new IOException(error);
        }
        return MeleeRulesLoader.load(yaml);
    }

    /** 정리표 수치와 접두사 매칭: 주먹 1, 도구 5(등급 접미사 포함), 칼 10, 단검 20. 표에 없는 아이템은 건드리지 않는다. */
    @Test
    void damageTableMatchesDesign() throws IOException {
        var rules = rules();

        assertEquals(1, rules.damageFor(true, "").getAsDouble());
        assertEquals(5, rules.damageFor(false, "shktown:logging_axe_d").getAsDouble());
        assertEquals(5, rules.damageFor(false, "shktown:mining_pickaxe_basic").getAsDouble());
        assertEquals(5, rules.damageFor(false, "shktown:farming_sickle_e").getAsDouble());
        assertEquals(5, rules.damageFor(false, "shktown:fishing_rod_basic").getAsDouble());
        assertEquals(10, rules.damageFor(false, "shktown:slaughter_knife").getAsDouble());
        assertEquals(20, rules.damageFor(false, "shktown:crafting_dagger").getAsDouble());
        assertTrue(rules.damageFor(false, "").isEmpty());
        assertTrue(rules.damageFor(false, "shktown:soybean").isEmpty());
        assertEquals(10, rules.intervalTicks());
    }

    /** 간격 안의 두 번째 공격은 막고, 간격이 지나면 허용한다. 플레이어마다 따로 센다. */
    @Test
    void gateBlocksAttacksInsideIntervalPerPlayer() {
        var gate = new MeleeRules.Gate(10);
        var a = UUID.randomUUID();
        var b = UUID.randomUUID();

        assertTrue(gate.allow(a, 100));
        assertFalse(gate.allow(a, 105));
        assertFalse(gate.allow(a, 109));
        assertTrue(gate.allow(b, 105));
        assertTrue(gate.allow(a, 110));
        gate.forget(a);
        assertTrue(gate.allow(a, 111));
    }
}
