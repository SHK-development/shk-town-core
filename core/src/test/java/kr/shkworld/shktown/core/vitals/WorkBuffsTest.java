package kr.shkworld.shktown.core.vitals;

import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.vitals.WorkBuffs.Part;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** 버프 출처 합산과 콘텐츠별 판정 값 (버프 통합표 2026-12-23). */
class WorkBuffsTest {
    private static final UUID PLAYER = new UUID(0, 1);

    private static BuffLookup source(Map<BuffEffect, Double> values) {
        return (player, effect) -> values.getOrDefault(effect, 0.0);
    }

    private static WorkBuffs read(LicenseType license, Map<BuffEffect, Double> values) {
        return WorkBuffs.of(source(values), PLAYER, license);
    }

    @Test
    void everyTableRowHasOneEffect() {
        var numbers = Arrays.stream(BuffEffect.values()).map(BuffEffect::number).collect(Collectors.toSet());
        assertEquals(BuffEffect.values().length, numbers.size(), "번호가 겹치지 않는다");
        for (int number = 1; number <= 73; number++) {
            assertEquals(number != 16, numbers.contains(number), number + "번 (16번 성장시간만 검토 중)");
        }
    }

    @Test
    void sourcesAreSummedAndCappedPerEffect() {
        var sources = new BuffSources();
        assertEquals(0, sources.total(PLAYER, BuffEffect.EXTRA_WOOD));
        sources.add(source(Map.of(BuffEffect.EXTRA_WOOD, 3.5, BuffEffect.MAX_HEALTH, 5.0)));
        sources.add(source(Map.of(BuffEffect.EXTRA_WOOD, 6.0)));
        assertEquals(9.5, sources.total(PLAYER, BuffEffect.EXTRA_WOOD), 1e-9, "음식 + 장비");
        sources.caps(Map.of(BuffEffect.EXTRA_WOOD, 8.0));
        assertEquals(8, sources.total(PLAYER, BuffEffect.EXTRA_WOOD), 1e-9);
        assertEquals(5, sources.total(PLAYER, BuffEffect.MAX_HEALTH), 1e-9, "상한을 적지 않은 효과는 그대로");
    }

    @Test
    void sharedEffectsAreAddedOnceToEachJob() {
        var values = new EnumMap<BuffEffect, Double>(BuffEffect.class);
        values.put(BuffEffect.CUT_WOOD, 1.0);
        values.put(BuffEffect.CUT_GATHER, 2.0);
        values.put(BuffEffect.WORKTIME_WOOD, 5.0);
        values.put(BuffEffect.WORKTIME_GATHER, 10.0);
        values.put(BuffEffect.EXTRA_LIFE, 7.0);
        assertEquals(294, read(LicenseType.WOODCUTTING, values).ticks(400), "버프 통합표 예시: 20초, −3초, 15%");
        assertEquals(7, read(LicenseType.WOODCUTTING, values).value(Part.EXTRA), 1e-9);
        assertEquals(7, read(LicenseType.SKINNING, values).value(Part.EXTRA), 1e-9, "전체 생활은 도축에도");
        assertEquals(400, read(LicenseType.SKINNING, values).ticks(400), "전체 채집은 벌목·채광·낚시만");
        assertEquals(0, read(LicenseType.CRAFTING, values).value(Part.EXTRA), "전체 생활은 전문 직업에 걸리지 않는다");
    }

    @Test
    void experienceAddsJobCategoryAndTotal() {
        var values = Map.of(BuffEffect.XP_SLAUGHTER, 10.0, BuffEffect.XP_LIFE, 5.0, BuffEffect.XP_ALL, 10.0,
                BuffEffect.XP_PROFESSIONAL, 50.0);
        assertEquals(16, read(LicenseType.SKINNING, values).experience(13), "버프 통합표 예시: 13 × (1 + 10% + 15%)");
        assertEquals(115, read(LicenseType.MINING, values).experience(100), "생활 5% + 전체 10%");
        assertEquals(160, read(LicenseType.COOKING, values).experience(100), "전문 50% + 전체 10%");
    }

    @Test
    void extraComesBeforeDoublingAndBothStopAtHundred() {
        var random = new Random(1);
        var sure = read(LicenseType.MINING, Map.of(BuffEffect.EXTRA_MINE, 85.0, BuffEffect.EXTRA_LIFE, 30.0,
                BuffEffect.DOUBLE_MINE, 100.0));
        assertTrue(sure.extra(random), "85% + 30%는 100%로 멈춘다");
        assertEquals(8, sure.doubled(3 + (sure.extra(random) ? 1 : 0), random), "버프 통합표 예시: (3 + 1) × 2");
        assertEquals(2, sure.doubled(1, random), "버프 통합표 예시: 희귀품·부산물·재활용은 × 2만");
        assertEquals(Map.of("a", 2, "b", 6), sure.doubled(Map.of("a", 1, "b", 3), random));
        assertEquals(Map.of("a", 1), WorkBuffs.NONE.doubled(Map.of("a", 1), random));
    }

    @Test
    void doublingIsRolledPerKind() {
        var half = WorkBuffs.of(Map.of(Part.DOUBLE, 50.0));
        var random = new Random(7);
        boolean mixed = false;
        for (int i = 0; i < 100; i++) {
            mixed |= Set.copyOf(half.doubled(Map.of("a", 1, "b", 1), random).values()).size() == 2;
        }
        assertTrue(mixed, "종류마다 따로 판정하므로 한쪽만 2배가 될 수 있다");
    }
}
