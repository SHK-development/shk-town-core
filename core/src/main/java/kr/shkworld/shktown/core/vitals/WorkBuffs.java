package kr.shkworld.shktown.core.vitals;

import kr.shkworld.shktown.core.license.LicenseCategory;
import kr.shkworld.shktown.core.license.LicenseType;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.random.RandomGenerator;

import static kr.shkworld.shktown.core.vitals.BuffEffect.*;

/**
 * 한 콘텐츠의 판정에 쓰는 버프 합계 (버프 통합표). 개별 효과에 통합 효과(전체 생활·전체 채집·전체 라이센스)를 한 번만 더한
 * 값이다. 판정하는 순간 {@link #of(BuffLookup, UUID, LicenseType)}로 읽어 쓰며, 읽은 뒤에는 바뀌지 않는다.
 */
public final class WorkBuffs {
    /** 판정에 쓰는 값의 종류. 단위는 {@link BuffEffect}와 같다. */
    public enum Part {
        /** 기본 산출물 +1개 확률(%) */
        EXTRA,
        /** 2배 획득 확률(%) */
        DOUBLE,
        /** 고정 감소 시간(초) */
        CUT,
        /** 시간 감소율(%) */
        WORKTIME,
        /** 성공률(%p) */
        SUCCESS,
        /** 재료·감정 대상 파괴 확률 감소(%p) */
        PROTECT,
        /** 망치·돋보기 파괴 확률 감소(%p) */
        PROTECT_TOOL,
        /** 재료·씨앗 소모 방지 확률(%) */
        KEEP,
        /** 부산물 확률 증가율(%) */
        BYPRODUCT,
        /** 경험치 증가율(%) */
        XP
    }

    public static final WorkBuffs NONE = new WorkBuffs(Map.of());

    private static final Map<LicenseType, Map<Part, List<BuffEffect>>> EFFECTS = new EnumMap<>(LicenseType.class);

    static {
        put(LicenseType.WOODCUTTING, Part.CUT, CUT_WOOD, CUT_GATHER);
        put(LicenseType.WOODCUTTING, Part.WORKTIME, WORKTIME_WOOD, WORKTIME_GATHER);
        put(LicenseType.WOODCUTTING, Part.EXTRA, EXTRA_WOOD, EXTRA_LIFE);
        put(LicenseType.WOODCUTTING, Part.DOUBLE, DOUBLE_WOOD, DOUBLE_LIFE);

        put(LicenseType.MINING, Part.CUT, CUT_MINE, CUT_GATHER);
        put(LicenseType.MINING, Part.WORKTIME, WORKTIME_MINE, WORKTIME_GATHER);
        put(LicenseType.MINING, Part.EXTRA, EXTRA_MINE, EXTRA_LIFE);
        put(LicenseType.MINING, Part.DOUBLE, DOUBLE_MINE, DOUBLE_LIFE);

        put(LicenseType.FISHING, Part.CUT, CUT_FISH, CUT_GATHER);
        put(LicenseType.FISHING, Part.WORKTIME, FISH_WAIT, WORKTIME_GATHER);
        put(LicenseType.FISHING, Part.EXTRA, EXTRA_FISH, EXTRA_LIFE);
        put(LicenseType.FISHING, Part.DOUBLE, DOUBLE_FISH, DOUBLE_LIFE);

        put(LicenseType.FARMING, Part.EXTRA, EXTRA_FARM, EXTRA_LIFE);
        put(LicenseType.FARMING, Part.DOUBLE, DOUBLE_FARM, DOUBLE_LIFE);
        put(LicenseType.FARMING, Part.KEEP, KEEP_SEED);

        put(LicenseType.SKINNING, Part.EXTRA, EXTRA_SLAUGHTER, EXTRA_LIFE);
        put(LicenseType.SKINNING, Part.DOUBLE, DOUBLE_SLAUGHTER, DOUBLE_LIFE);
        put(LicenseType.SKINNING, Part.BYPRODUCT, BYPRODUCT_SLAUGHTER);
        put(LicenseType.SKINNING, Part.XP, XP_SLAUGHTER, XP_LIFE, XP_ALL);

        put(LicenseType.CRAFTING, Part.SUCCESS, SUCCESS_CRAFT);
        put(LicenseType.CRAFTING, Part.PROTECT, PROTECT_CRAFT);
        put(LicenseType.CRAFTING, Part.EXTRA, EXTRA_CRAFT);
        put(LicenseType.CRAFTING, Part.DOUBLE, DOUBLE_CRAFT);
        put(LicenseType.CRAFTING, Part.WORKTIME, WORKTIME_CRAFT);
        put(LicenseType.CRAFTING, Part.PROTECT_TOOL, PROTECT_HAMMER);
        put(LicenseType.CRAFTING, Part.KEEP, KEEP_CRAFT);

        put(LicenseType.WOODWORKING, Part.SUCCESS, SUCCESS_PROCESS);
        put(LicenseType.WOODWORKING, Part.PROTECT, PROTECT_PROCESS);
        put(LicenseType.WOODWORKING, Part.EXTRA, EXTRA_PROCESS);
        put(LicenseType.WOODWORKING, Part.DOUBLE, DOUBLE_PROCESS);
        put(LicenseType.WOODWORKING, Part.WORKTIME, WORKTIME_PROCESS);
        put(LicenseType.WOODWORKING, Part.KEEP, KEEP_PROCESS);

        put(LicenseType.SMELTING, Part.SUCCESS, SUCCESS_SMELT);
        put(LicenseType.SMELTING, Part.PROTECT, PROTECT_SMELT);
        put(LicenseType.SMELTING, Part.EXTRA, EXTRA_SMELT);
        put(LicenseType.SMELTING, Part.DOUBLE, DOUBLE_SMELT);
        put(LicenseType.SMELTING, Part.WORKTIME, WORKTIME_SMELT);
        put(LicenseType.SMELTING, Part.KEEP, KEEP_SMELT);

        put(LicenseType.RECYCLING, Part.DOUBLE, DOUBLE_RECYCLE);
        put(LicenseType.RECYCLING, Part.WORKTIME, WORKTIME_RECYCLE);

        put(LicenseType.COOKING, Part.EXTRA, EXTRA_COOKING);
        put(LicenseType.COOKING, Part.DOUBLE, DOUBLE_COOKING);
        put(LicenseType.COOKING, Part.CUT, CUT_COOKING);
        put(LicenseType.COOKING, Part.WORKTIME, WORKTIME_COOKING);
        put(LicenseType.COOKING, Part.SUCCESS, SUCCESS_COOKING);
        put(LicenseType.COOKING, Part.PROTECT, PROTECT_COOKING);

        put(LicenseType.THEFT, Part.SUCCESS, SUCCESS_THEFT);
        put(LicenseType.THEFT, Part.EXTRA, EXTRA_THEFT);
        put(LicenseType.THEFT, Part.DOUBLE, DOUBLE_THEFT);
        put(LicenseType.THEFT, Part.WORKTIME, WORKTIME_THEFT);

        put(LicenseType.APPRAISAL, Part.EXTRA, EXTRA_APPRAISAL);
        put(LicenseType.APPRAISAL, Part.DOUBLE, DOUBLE_APPRAISAL);
        put(LicenseType.APPRAISAL, Part.SUCCESS, SUCCESS_APPRAISAL);
        put(LicenseType.APPRAISAL, Part.PROTECT_TOOL, PROTECT_MAGNIFIER);
        put(LicenseType.APPRAISAL, Part.PROTECT, PROTECT_APPRAISAL);

        for (var license : LicenseType.values()) {
            var category = license.getCategory() == LicenseCategory.LIFE ? XP_LIFE : XP_PROFESSIONAL;
            EFFECTS.computeIfAbsent(license, key -> new EnumMap<>(Part.class))
                    .putIfAbsent(Part.XP, List.of(category, XP_ALL));
        }
    }

    private static void put(LicenseType license, Part part, BuffEffect... effects) {
        EFFECTS.computeIfAbsent(license, key -> new EnumMap<>(Part.class)).put(part, List.of(effects));
    }

    private final Map<Part, Double> values;

    private WorkBuffs(Map<Part, Double> values) {
        this.values = Map.copyOf(values);
    }

    /** 정해진 합계로 만든다. */
    public static WorkBuffs of(Map<Part, Double> values) {
        return new WorkBuffs(values);
    }

    /** 이 플레이어에게 지금 켜진 버프를 콘텐츠(라이센스)의 판정 값으로 모은다. */
    public static WorkBuffs of(BuffLookup buffs, UUID player, LicenseType license) {
        var values = new EnumMap<Part, Double>(Part.class);
        EFFECTS.get(license).forEach((part, effects) -> {
            double sum = effects.stream().mapToDouble(effect -> buffs.total(player, effect)).sum();
            if (sum != 0) {
                values.put(part, sum);
            }
        });
        return values.isEmpty() ? NONE : new WorkBuffs(values);
    }

    public double value(Part part) {
        return values.getOrDefault(part, 0.0);
    }

    /** 고정 감소와 감소율을 반영한 작업 시간(틱). */
    public int ticks(int base) {
        return BuffMath.reducedTicks(base, value(Part.CUT), value(Part.WORKTIME));
    }

    public int experience(int base) {
        return BuffMath.increased(base, value(Part.XP));
    }

    /** +1 판정 한 번. */
    public boolean extra(RandomGenerator random) {
        return BuffMath.chance(value(Part.EXTRA), random);
    }

    /** 한 종류의 2배 판정: 성공하면 수량 × 2. */
    public int doubled(int amount, RandomGenerator random) {
        return BuffMath.chance(value(Part.DOUBLE), random) ? amount * 2 : amount;
    }

    /** 종류마다 따로 2배를 판정한 결과 (순서 유지). */
    public LinkedHashMap<String, Integer> doubled(Map<String, Integer> items, RandomGenerator random) {
        var result = new LinkedHashMap<String, Integer>();
        items.forEach((item, amount) -> result.put(item, doubled(amount, random)));
        return result;
    }
}
