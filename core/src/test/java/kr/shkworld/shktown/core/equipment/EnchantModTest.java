package kr.shkworld.shktown.core.equipment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import kr.shkworld.shktown.core.equipment.EquipmentRules.Result;
import kr.shkworld.shktown.core.vitals.BuffEffect;
import kr.shkworld.shktown.core.vitals.BuffMath;
import org.junit.jupiter.api.Test;

/** 인첸트와 개조의 추첨과 판정 (enchant-mod.md). */
class EnchantModTest {
    private static final ModRules RULES = new ModRules(3, 3, 30, 0.5, 40, 25);

    @Test
    void drawsFollowTheTable() {
        var table = new Weighted<>(Map.of("a", 55.0, "b", 30.0, "c", 15.0));
        var seen = new HashMap<String, Integer>();
        var random = new Random(7);
        for (int i = 0; i < 100_000; i++) {
            seen.merge(table.roll(random), 1, Integer::sum);
        }
        assertEquals(0.55, seen.get("a") / 100_000.0, 0.01);
        assertEquals(0.30, seen.get("b") / 100_000.0, 0.01);
        assertEquals(0.15, seen.get("c") / 100_000.0, 0.01);
        assertThrows(IllegalArgumentException.class, () -> new Weighted<>(Map.of("a", 55.0, "b", 30.0)));
    }

    @Test
    void enchantKeepsItsGradeInTheOption() {
        var enchant = new Enchant("weakness", "나약함", BuffEffect.MAX_HEALTH,
                List.of(new Weighted<>(Map.of(-1.0, 100.0)), new Weighted<>(Map.of(-3.0, 60.0, -5.0, 40.0))),
                new Weighted<>(Map.of(1, 65.0, 2, 35.0)));
        assertEquals(new EquipOption("weakness:1", Map.of(BuffEffect.MAX_HEALTH, -1.0)), enchant.roll(1, new Random(1)));
        assertEquals("나약함 II", enchant.title(2));
        assertEquals(BuffRange.parse("-5.0~-3.0"), enchant.range(2));
    }

    @Test
    void targetsExpandClothingAndExclusions() {
        var clothing = EnumSet.of(EquipSlot.HEAD, EquipSlot.TOP, EquipSlot.FEET);
        assertEquals(List.of("rod", "head", "top"),
                ModTarget.list(List.of("rod", "clothing", "-feet"), clothing).stream().map(ModTarget::id).toList());
        assertEquals("낚싯대", ModTarget.of("rod").label());
        assertThrows(IllegalArgumentException.class, () -> ModTarget.list(List.of("-feet"), clothing));
        assertThrows(IllegalArgumentException.class, () -> ModTarget.of("tail"));
    }

    @Test
    void everyEffectOfAModIsRolledInItsOwnRange() {
        var mod = new EquipMod("m", "광적인", "III", List.of(ModTarget.of("top")),
                Map.of(BuffEffect.WORKTIME_MINE, BuffRange.parse("0.5~5.0"), BuffEffect.MAX_HEALTH, BuffRange.parse("-15~-1")));
        var random = new Random(3);
        for (int i = 0; i < 500; i++) {
            var buffs = mod.roll(random).buffs();
            double time = buffs.get(BuffEffect.WORKTIME_MINE);
            assertTrue(time >= 0.5 && time <= 5 && Math.abs(time * 10 - Math.round(time * 10)) < 1e-9, "0.1 간격: " + time);
            double health = buffs.get(BuffEffect.MAX_HEALTH);
            assertTrue(health >= -15 && health <= -1 && health == Math.rint(health), "1 간격: " + health);
        }
    }

    @Test
    void boostersRaiseTheRateUpToFifty() {
        assertEquals(30, RULES.rate(0));
        assertEquals(30.5, RULES.rate(1));
        assertEquals(50, RULES.rate(40));
        assertEquals(50, RULES.rate(99));
        var random = new Random(11);
        var seen = new HashMap<Result, Integer>();
        for (int i = 0; i < 100_000; i++) {
            seen.merge(RULES.roll(40, random), 1, Integer::sum);
        }
        assertEquals(0.5, seen.get(Result.SUCCESS) / 100_000.0, 0.01);
        assertEquals(0.125, seen.get(Result.WORN) / 100_000.0, 0.01, "실패의 25%");
    }

    @Test
    void penaltiesLengthenWorkAndConsumption() {
        assertEquals(100, BuffMath.reducedTicks(100, 0, 0));
        assertEquals(102, BuffMath.reducedTicks(100, 0, -3), "5초 × 1.03 = 5.15초 → 5.1초");
        assertEquals(96, BuffMath.reducedTicks(100, 0, 3), "5초 ÷ 1.03 = 4.85초 → 4.8초");
        assertEquals(1.05, BuffMath.saved(1, -5), 1e-9);
        assertEquals(0, BuffMath.saved(10, 120));
    }
}
