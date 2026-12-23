package kr.shkworld.shktown.config.living;

import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.vitals.BuffMath;
import kr.shkworld.shktown.core.vitals.WorkBuffs;
import kr.shkworld.shktown.core.vitals.WorkBuffs.Part;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.IntUnaryOperator;
import java.util.random.RandomGenerator;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 생활 직업의 기본 산출물 추가 버프 (COOK-REQ-040). 버프 %p는 기존 추가 획득 확률에 더해 한 번 판정하고(최대 +1개),
 * 버프가 0이면 기존 결과와 같다. 희귀 드롭·부산물·등급 2배 수확은 기존 판정 그대로다.
 */
class BuffedRulesTest {
    private static YamlConfiguration yaml(String name) {
        var stream = Objects.requireNonNull(BuffedRulesTest.class.getResourceAsStream("/" + name), name);
        return YamlConfiguration.loadConfiguration(new InputStreamReader(stream, StandardCharsets.UTF_8));
    }

    /** nextInt(bound)가 bound에 따라 정해진 값을 돌려주는 난수. */
    private static RandomGenerator byBound(IntUnaryOperator value, List<Integer> bounds) {
        return new RandomGenerator() {
            @Override
            public long nextLong() {
                throw new UnsupportedOperationException();
            }

            @Override
            public int nextInt(int bound) {
                bounds.add(bound);
                return value.applyAsInt(bound);
            }
        };
    }

    private static WorkBuffs extra(double percent) {
        return WorkBuffs.of(Map.of(Part.EXTRA, percent));
    }

    private static RandomGenerator always(int value) {
        return byBound(bound -> value, new ArrayList<>());
    }

    @Test
    void resourceNodeExtraAddsBuffToToolChance() {
        var wood = ResourceNodeRulesLoader.load(LicenseType.WOODCUTTING, yaml("woodcutting.yml"));
        var axe = wood.tools().get("shktown:logging_axe_d"); // 추가 2% = 200만분율
        assertEquals(2, axe.extraPercent());
        assertEquals(2, wood.quantity(199, axe, 0), "버프 0: 도구 확률만 (2%의 경계 안)");
        assertEquals(1, wood.quantity(200, axe, 0), "2%의 경계 밖");
        assertEquals(2, wood.quantity(549, axe, 3.5), "2% + 3.5%p = 5.5%: 549는 안");
        assertEquals(1, wood.quantity(550, axe, 3.5), "5.5% 경계 밖");
        var basic = wood.tools().get("shktown:logging_axe_basic");
        assertEquals(2, wood.quantity(349, basic, 3.5), "도구 추가가 0%여도 버프만으로 판정");
        assertEquals(1, wood.quantity(0, basic, 0), "추가 0%이고 버프도 0이면 항상 1개");
        assertEquals(2, wood.quantity(9999, basic, 100), "합이 100%면 항상 추가 (그래도 최대 +1)");
    }

    @Test
    void miningUsesTheSameExtraRule() {
        var mining = ResourceNodeRulesLoader.load(LicenseType.MINING, yaml("mining.yml"));
        var pick = mining.tools().values().iterator().next();
        assertEquals(2, mining.quantity(0, pick, 100), "채광도 같은 규칙: 합이 100%면 항상 추가");
        assertEquals(mining.quantity(pick.extraPercent(), pick), mining.quantity(pick.extraPercent() * 100, pick, 0),
                "버프 0이면 기존 판정(0~99)과 같은 경계");
    }

    @Test
    void farmingBuffAddsToSickleChanceInOneRoll() throws Exception {
        var rules = FarmingRulesLoader.load(yaml("farming.yml"));
        String sickle = "shktown:farming_sickle_d"; // 2% = 200만분율
        // 판정 순서: 낫 추가 → 등급 2배. 2배는 항상 빗나감(9999)
        var seq = new int[]{249, 9999};
        assertEquals(2, rules.amount(9, sickle, extra(0.5), sequence(seq)), "2% + 0.5%p = 2.5%: 249는 안");
        assertEquals(1, rules.amount(9, sickle, extra(0.5), sequence(new int[]{250, 9999})), "2.5% 경계 밖");
        assertEquals(1, rules.amount(9, sickle, extra(0), sequence(new int[]{200, 9999})), "버프 0이면 기존 판정");
        assertEquals(4, rules.amount(5, sickle, extra(6), sequence(new int[]{0, 0})), "추가와 2배(5급 6%)가 모두 나면 (1+1)×2");
        assertEquals(rules.amount(5, sickle, sequence(new int[]{100, 100})), rules.amount(5, sickle, extra(0), sequence(new int[]{100, 100})));
    }

    private static RandomGenerator sequence(int[] values) {
        var index = new int[]{0};
        return new RandomGenerator() {
            @Override
            public long nextLong() {
                throw new UnsupportedOperationException();
            }

            @Override
            public int nextInt(int bound) {
                return values[index[0]++];
            }
        };
    }

    @Test
    void slaughterBuffAddsToMeatChanceAndLeavesByProductsAlone() {
        var rules = SlaughterRulesLoader.load(yaml("skinning.yml"));
        var chicken = rules.animal("chicken").orElseThrow();
        // 9급 추가 고기 3%(300). 9999는 모든 부산물을 빗나가게 한다.
        var meat = "shktown:slaughter_raw_chicken";
        assertEquals(2, rules.rewards(chicken, 9, extra(3.5), always(649)).get(meat), "3% + 3.5%p = 6.5%: 649는 안");
        assertEquals(1, rules.rewards(chicken, 9, extra(3.5), always(650)).get(meat), "6.5% 경계 밖");
        assertEquals(rules.rewards(chicken, 9, always(299)), rules.rewards(chicken, 9, extra(0), always(299)), "버프 0이면 기존과 같다");
        var bounds = new ArrayList<Integer>();
        rules.rewards(chicken, 9, extra(3.5), byBound(b -> 9999, bounds));
        assertEquals(1 + chicken.byProducts().size(), bounds.size(), "추가 고기는 한 번 판정, 부산물은 각각 독립 판정 (버프가 판정 수를 늘리지 않는다)");
    }

    @Test
    void fishingBuffRollsOneExtraBaseFishBeforeRareAndFloat() throws Exception {
        var rules = FishingRulesLoader.load(yaml("fishing.yml"));
        // 첫 판정(bound 10000)이 버프 판정, bound 100은 어종, 나머지 10000은 희귀 판정 (모두 빗나감)
        var first = new boolean[]{true};
        IntUnaryOperator hit = bound -> {
            if (bound == 100) {
                return 0;
            }
            if (first[0]) {
                first[0] = false;
                return 499; // 5% 안
            }
            return 9999;
        };
        var rewards = rules.roll(9, false, extra(5), byBound(hit, new ArrayList<>()));
        assertEquals(1, rewards.size(), "희귀 아이템은 모두 빗나감");
        assertEquals(2, rewards.get(0).amount(), "기본 물고기가 1개 더");

        var withFloat = rules.roll(9, true, extra(5), byBound(bound -> bound == 100 ? 0 : (bound == 10000 ? 499 : 0), new ArrayList<>()));
        assertEquals(2 * 2, withFloat.get(0).amount(), "낚시찌 배수는 추가분까지 곱한다");

        first[0] = true;
        var miss = rules.roll(9, false, extra(5), byBound(bound -> bound == 100 ? 0 : 500, new ArrayList<>()));
        assertEquals(1, miss.get(0).amount(), "5% 경계 밖(500)이면 추가 없음");
    }

    @Test
    void fishingWithoutBuffRollsExactlyAsBefore() throws Exception {
        var rules = FishingRulesLoader.load(yaml("fishing.yml"));
        var plainBounds = new ArrayList<Integer>();
        var buffedBounds = new ArrayList<Integer>();
        rules.roll(7, false, byBound(bound -> 0, plainBounds));
        rules.roll(7, false, extra(0), byBound(bound -> 0, buffedBounds));
        assertEquals(plainBounds, buffedBounds, "버프 0이면 난수를 더 뽑지 않아 기존 판정과 같다");
    }

    @Test
    void doublingAndByProductBuffsApplyPerKind() throws Exception {
        var slaughter = SlaughterRulesLoader.load(yaml("skinning.yml"));
        var chicken = slaughter.animal("chicken").orElseThrow();
        var doubled = WorkBuffs.of(Map.of(Part.DOUBLE, 100.0));
        var plain = slaughter.rewards(chicken, 9, always(0));
        var twice = slaughter.rewards(chicken, 9, doubled, always(0));
        plain.forEach((item, amount) -> assertEquals(amount * 2, twice.get(item), item + ": 고기와 부산물 모두 2배"));
        var byProduct = chicken.byProducts().getFirst();
        int justOutside = byProduct.chance();
        assertFalse(slaughter.rewards(chicken, 9, always(justOutside)).containsKey(byProduct.item()), "기본 확률 경계 밖");
        assertTrue(slaughter.rewards(chicken, 9, WorkBuffs.of(Map.of(Part.BYPRODUCT, 20.0)), always(justOutside))
                .containsKey(byProduct.item()), "부산물 확률 × 1.2");

        var farming = FarmingRulesLoader.load(yaml("farming.yml"));
        assertEquals(4, farming.amount(9, "shktown:farming_sickle_d", WorkBuffs.of(Map.of(Part.EXTRA, 100.0, Part.DOUBLE, 100.0)),
                always(9999)), "등급 2배와 버프 2배는 한 번만 판정: (1 + 1) × 2");

        var fishing = FishingRulesLoader.load(yaml("fishing.yml"));
        fishing.roll(9, true, doubled, byBound(bound -> 0, new ArrayList<>()))
                .forEach(reward -> assertEquals(4, reward.amount(), reward.item() + ": 종류마다 2배 × 낚시찌 2배"));
    }

    @Test
    void fishingWaitIncludesGradeAndGearBeforeTheBuff() throws Exception {
        var rules = FishingRulesLoader.load(yaml("fishing.yml"));
        var buffs = WorkBuffs.of(Map.of(Part.CUT, 1.0, Part.WORKTIME, 25.0));
        for (int grade = 5; grade <= 9; grade++) {
            double plain = rules.baseWait() * 0.9 + rules.waitAdder(grade, 0.9, -10, WorkBuffs.NONE);
            double buffed = rules.baseWait() * 0.9 + rules.waitAdder(grade, 0.9, -10, buffs);
            assertEquals(BuffMath.reducedTicks((int) Math.round(plain), 1, 25), buffed, 1, grade + "급: 낚싯대·등급을 반영한 대기에서 줄인다");
        }
    }
}
