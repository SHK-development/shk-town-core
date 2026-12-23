package kr.shkworld.shktown.config.living;

import kr.shkworld.shktown.core.living.fishing.FishingRules;

import kr.shkworld.shktown.core.living.fishing.Stacks;

import org.bukkit.configuration.file.YamlConfiguration;
import kr.shkworld.shktown.core.vitals.WorkBuffs;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FishingRulesTest {
    private static final String YAML = """
            rods: ['shktown:fishing_rod_basic']
            wait:
              base-ticks: 200
              ticks: {'9': 200, '8': 190, '7': 180, '6': 170, '5': 160}
            catch:
              xp-per-catch: 2
              ids: ['shktown:fishing_perch', 'shktown:fishing_carp', 'shktown:fishing_salmon']
              weights:
                '9': [100, 0, 0]
                '8': [95, 5, 0]
                '7': [90, 10, 0]
                '6': [80, 15, 5]
                '5': [70, 20, 10]
              extras:
                'shktown:fishing_clam': 10
                'shktown:fishing_shrimp': 10
                'shktown:fishing_aquamarine': 0.3
                'shktown:fishing_pearl': 0.3
                'shktown:fishing_ambergris': 0.4
            float: {item: 'shktown:fishing_float', multiplier: 2}
            """;

    private static FishingRules rules(String yaml) throws Exception {
        var config = new YamlConfiguration();
        config.loadFromString(yaml);
        return FishingRulesLoader.load(config);
    }

    @Test
    void waitTicksShortenByHalfSecondPerGrade() throws Exception {
        var rules = rules(YAML);
        assertEquals(List.of(0.0, -10.0, -20.0, -30.0, -40.0),
                List.of(rules.waitAdder(9, 1, 0, WorkBuffs.NONE), rules.waitAdder(8, 1, 0, WorkBuffs.NONE), rules.waitAdder(7, 1, 0, WorkBuffs.NONE), rules.waitAdder(6, 1, 0, WorkBuffs.NONE), rules.waitAdder(5, 1, 0, WorkBuffs.NONE)));
        assertEquals(-40, rules.waitAdder(3, 1, 0, WorkBuffs.NONE), "5급보다 높은 등급은 5급 규칙");
    }

    @Test
    void fishBoundariesFollowWeights() throws Exception {
        var rules = rules(YAML);
        assertEquals("shktown:fishing_perch", rules.fish(8, 94));
        assertEquals("shktown:fishing_carp", rules.fish(8, 95));
        assertEquals("shktown:fishing_perch", rules.fish(9, 99));
        assertEquals("shktown:fishing_salmon", rules.fish(5, 99));
    }

    @Test
    void floatDoublesEveryRewardWithoutChangingWhatIsRolled() throws Exception {
        // Arrange: 같은 시드 → 같은 판정
        var rules = rules(YAML);
        var plain = rules.roll(5, false, new SplittableRandom(42));
        var doubled = rules.roll(5, true, new SplittableRandom(42));

        // Assert: 같은 아이템, 수량만 2배 (확률 불변, 판정 실패 아이템에는 적용 없음)
        assertEquals(plain.size(), doubled.size());
        for (int i = 0; i < plain.size(); i++) {
            assertEquals(plain.get(i).item(), doubled.get(i).item());
            assertEquals(1, plain.get(i).amount());
            assertEquals(2, doubled.get(i).amount());
        }
    }

    @Test
    void sevenGradeCarpRateIsAboutTenPercent() throws Exception {
        var rules = rules(YAML);
        var random = new SplittableRandom(7);
        int carp = 0;
        int trials = 100_000;
        for (int i = 0; i < trials; i++) {
            if (rules.roll(7, false, random).get(0).item().equals("shktown:fishing_carp")) {
                carp++;
            }
        }
        double rate = carp / (double) trials;
        assertTrue(rate > 0.09 && rate < 0.11, "7급 잉어 비율: " + rate);
    }

    @Test
    void weightsMustSumTo100() {
        assertThrows(IllegalArgumentException.class, () -> rules(YAML.replace("[95, 5, 0]", "[95, 4, 0]")));
    }

    @Test
    void waitTicksAboveBaseAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> rules(YAML.replace("'9': 200,", "'9': 210,")));
    }

    @Test
    void stacksSplitByActualMaxStackSize() {
        assertEquals(List.of(20, 20, 5), Stacks.split(45, 20));
        assertEquals(List.of(2), Stacks.split(2, 64));
        assertEquals(List.of(1, 1), Stacks.split(2, 1));
        assertEquals(List.of(), Stacks.split(0, 20));
    }

    @Test
    void bundledConfigLoads() throws Exception {
        var config = new YamlConfiguration();
        try (var reader = new java.io.InputStreamReader(java.util.Objects.requireNonNull(
                FishingRulesTest.class.getResourceAsStream("/fishing.yml")), java.nio.charset.StandardCharsets.UTF_8)) {
            config.load(reader);
        }
        var rules = FishingRulesLoader.load(config);
        assertEquals(-40, rules.waitAdder(5, 1, 0, WorkBuffs.NONE));
        assertEquals(2, rules.experience());
        assertEquals(5, rules.extras().size());
        assertEquals(30, rules.extras().get("shktown:fishing_aquamarine"), "0.3% = 30/10000");
    }
}
