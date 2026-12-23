package kr.shkworld.shktown.core.equipment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.random.RandomGenerator;

import kr.shkworld.shktown.core.equipment.EquipmentRules.Result;
import kr.shkworld.shktown.core.equipment.EquipmentRules.Service;
import kr.shkworld.shktown.core.vitals.BuffEffect;
import org.junit.jupiter.api.Test;

/** 기본 장비 시스템 기획서(2026-12-23)의 적용 예시 (equipment.md). */
class EquipmentRulesTest {
    private static final Service CLOTHING = new Service(3000, 2000, 1500, 60, 10);
    private static final Service ACCESSORY = new Service(5500, 4500, 2750, 60, 20);

    private static EquipmentType type(EquipSlot... slots) {
        return new EquipmentType("test:item", Set.of(slots), EquipCategory.CLOTHING, Map.of(), false);
    }

    /** 정한 값을 차례로 돌려주는 난수. */
    private static RandomGenerator rolls(double... values) {
        var next = Arrays.stream(values).iterator();
        return new RandomGenerator() {
            @Override
            public long nextLong() {
                throw new AssertionError("nextDouble만 쓴다");
            }

            @Override
            public double nextDouble() {
                return next.next();
            }
        };
    }

    @Test
    void nineteenSlotsAndElevenAppearanceSlots() {
        assertEquals(19, EquipSlot.values().length);
        assertEquals(11, Arrays.stream(EquipSlot.values()).filter(EquipSlot::appearance).count());
        assertEquals(EnumSet.range(EquipSlot.HEAD, EquipSlot.FEET),
                EnumSet.copyOf(Arrays.stream(EquipSlot.values()).filter(EquipSlot::armor).toList()));
        assertEquals(EquipSlot.OUTER, EquipSlot.byArmorSlot(38).orElseThrow());
        assertEquals(EquipSlot.EAR, EquipSlot.byId("ear").orElseThrow());
        assertTrue(EquipSlot.byArmorSlot(-1).isEmpty());
    }

    @Test
    void maskNeedsEyesNoseAndMouthEmpty() {
        var mask = type(EquipSlot.EYES, EquipSlot.NOSE, EquipSlot.MOUTH);
        var worn = EquipmentRules.occupied(List.of(type(EquipSlot.EYES), type(EquipSlot.MOUTH)));
        assertEquals(EnumSet.of(EquipSlot.EYES, EquipSlot.MOUTH), EquipmentRules.blocking(mask, worn));
        assertEquals(Set.of(), EquipmentRules.blocking(mask, Set.of()));
        assertEquals(EquipSlot.EYES, mask.home());
        assertEquals(EquipSlot.OUTER, type(EquipSlot.TOP, EquipSlot.OUTER).home(), "갑옷 칸이 우선");
    }

    @Test
    void ringFingerIsOnlyForWeddingRings() {
        assertThrows(IllegalArgumentException.class, () -> type(EquipSlot.RING));
        assertThrows(IllegalArgumentException.class, () -> type());
        assertThrows(IllegalArgumentException.class, () -> new EquipmentType("test:ring", Set.of(EquipSlot.INDEX),
                EquipCategory.ACCESSORY, Map.of(), true));
        assertFalse(new EquipmentType("test:ring", Set.of(EquipSlot.RING), EquipCategory.ACCESSORY, Map.of(), true).durable());
    }

    @Test
    void goldNecklaceAddsBaseEnchantAndModOnce() {
        var necklace = new EquipmentType("test:necklace", Set.of(EquipSlot.NECK), EquipCategory.ACCESSORY,
                Map.of(BuffEffect.MAX_HEALTH, 5.0), false);
        var state = EquipmentState.fresh().enchanted(new EquipOption("e", Map.of(BuffEffect.MAX_HEALTH, 4.0)))
                .modified(new EquipOption("m", Map.of(BuffEffect.MAX_HEALTH, 5.0)));
        assertEquals(Map.of(BuffEffect.MAX_HEALTH, 14.0), state.buffs(necklace));
        var broken = new EquipmentState(0, 10, state.enchant(), state.mod());
        assertEquals(Map.of(), broken.buffs(necklace), "파괴된 장비는 효과가 없다");
    }

    @Test
    void deathWearsGlovesToBrokenAndShoesToFive() {
        assertTrue(new EquipmentState(1, 10, null, null).worn().broken());
        assertEquals(5, new EquipmentState(6, 10, null, null).worn().durability());
    }

    @Test
    void failureLowersTheMaximumAndCapsTheCurrentValue() {
        assertEquals(new EquipmentState(5, 9, null, null), new EquipmentState(5, 10, null, null).lessened(1));
        assertEquals(new EquipmentState(9, 9, null, null), EquipmentState.fresh().lessened(1));
        assertEquals(new EquipmentState(0, 0, null, null), new EquipmentState(1, 1, null, null).lessened(1));
    }

    @Test
    void reviveLowersMaximumByTwoAndKeepsOptions() {
        var enchant = new EquipOption("e", Map.of(BuffEffect.SPEED, 0.001));
        var mod = new EquipOption("m", Map.of());
        var state = new EquipmentState(0, 10, enchant, mod);
        for (int expected : new int[] {8, 6, 4, 2}) {
            assertTrue(state.revivable());
            state = state.revived();
            assertEquals(new EquipmentState(expected, expected, enchant, mod), state);
            assertFalse(state.repairable(), "부활 뒤 최대치를 넘겨 수리할 수 없다");
            state = new EquipmentState(0, expected, enchant, mod);
        }
        assertFalse(state.revivable(), "0/2는 복구 불가");
        assertThrows(IllegalStateException.class, state::revived);
        assertFalse(EquipmentState.fresh().revivable(), "파괴되지 않은 장비");
    }

    @Test
    void enchantMustBeRemovedFirstButModIsReplaced() {
        var first = new EquipOption("a", Map.of());
        var second = new EquipOption("b", Map.of());
        var state = EquipmentState.fresh().enchanted(first).modified(first);
        assertThrows(IllegalStateException.class, () -> state.enchanted(second));
        assertEquals(second, state.modified(second).mod());
        assertEquals(first, state.modified(second).enchant());
    }

    @Test
    void glassesRepairExample() {
        assertEquals(4500, ACCESSORY.fee(true));
        assertEquals(5500, ACCESSORY.fee(false));
        assertEquals(2750, ACCESSORY.treasury());
        var glasses = new EquipmentState(3, 8, null, null);
        assertEquals(4, EquipmentRules.repair(glasses, ACCESSORY.roll(0, rolls(0.599))).durability());
        assertEquals(new EquipmentState(3, 7, null, null), EquipmentRules.repair(glasses, ACCESSORY.roll(0, rolls(0.6, 0.199))));
        assertEquals(3, EquipmentRules.repair(glasses, ACCESSORY.roll(0, rolls(0.6, 0.2))).durability());
        assertThrows(IllegalStateException.class, () -> new EquipmentState(0, 8, null, null).repaired());
    }

    @Test
    void handheldLosesAShareOfItsOriginalMaximum() {
        int loss = EquipmentRules.loss(1000, 5);
        var once = new EquipmentState(980, 1000, null, null).lessened(loss);
        assertEquals(new EquipmentState(950, 950, null, null), once);
        assertEquals(new EquipmentState(900, 900, null, null), once.lessened(loss), "줄어든 값이 아니라 처음 값의 5%");
        assertEquals(new EquipmentState(100, 129, null, null), new EquipmentState(100, 135, null, null).lessened(EquipmentRules.loss(135, 5)));
        assertEquals(1, EquipmentRules.loss(10, 5), "최소 1");
        assertEquals(new EquipmentState(0, 0, null, null), new EquipmentState(3, 4, null, null).lessened(6));
    }

    @Test
    void handheldHasNoSlotsAndUsesTheClothingFeesByDefault() {
        var axe = EquipmentType.handheld("test:axe", HandheldKind.AXE);
        assertTrue(axe.slots().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> new EquipmentType("test:axe", Set.of(), EquipCategory.HANDHELD, Map.of(), false));
        assertThrows(IllegalArgumentException.class, () -> new EquipmentType("test:top", Set.of(), EquipCategory.CLOTHING, Map.of(), false));
        var services = EquipmentRules.checked(Map.of(EquipCategory.CLOTHING, CLOTHING, EquipCategory.ACCESSORY, ACCESSORY));
        assertEquals(CLOTHING, services.get(EquipCategory.HANDHELD));
    }

    @Test
    void failedEnchantRemovalKeepsTheEnchantEvenWhenBroken() {
        var enchant = new EquipOption("e", Map.of());
        var mask = new EquipmentState(1, 1, enchant, enchant);
        var worn = EquipmentRules.removeEnchant(mask, CLOTHING.roll(0, rolls(0.9, 0.099)), 1);
        assertEquals(new EquipmentState(0, 0, enchant, enchant), worn, "1/1은 0/0이 되어 파괴된다");
        assertTrue(worn.broken());
        assertFalse(worn.revivable());
        assertEquals(mask, EquipmentRules.removeEnchant(mask, CLOTHING.roll(0, rolls(0.9, 0.1)), 1));
        var removed = EquipmentRules.removeEnchant(mask, Result.SUCCESS, 1);
        assertEquals(new EquipmentState(1, 1, null, enchant), removed, "개조서와 내구도는 그대로");
    }

    @Test
    void repairBuffRaisesSuccessButNotTheWearRate() {
        assertEquals(70, CLOTHING.successRate(10));
        assertEquals(100, CLOTHING.successRate(50));
        assertEquals(Result.SUCCESS, CLOTHING.roll(10, rolls(0.699)));
        assertEquals(Result.KEPT, CLOTHING.roll(10, rolls(0.7, 0.1)), "감소 확률은 10% 그대로");
    }

    @Test
    void serviceValuesAreChecked() {
        assertThrows(IllegalArgumentException.class, () -> new Service(3000, 4000, 1500, 60, 10));
        assertThrows(IllegalArgumentException.class, () -> new Service(3000, 2000, 1500, 101, 10));
        assertThrows(IllegalArgumentException.class, () -> EquipmentRules.checked(Map.of(EquipCategory.CLOTHING, CLOTHING)));
    }
}
