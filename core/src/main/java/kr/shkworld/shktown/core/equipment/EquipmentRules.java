package kr.shkworld.shktown.core.equipment;

import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.random.RandomGenerator;

/** 착용 충돌과 수리·인첸트 제거 판정 (equipment.md 1.1, 1.5). */
public final class EquipmentRules {
    private EquipmentRules() {}

    /** 착용한 장비들이 점유한 부위. */
    public static Set<EquipSlot> occupied(Collection<EquipmentType> worn) {
        var slots = EnumSet.noneOf(EquipSlot.class);
        worn.forEach(type -> slots.addAll(type.slots()));
        return slots;
    }

    /** 이 장비를 착용하려면 먼저 비워야 하는 부위. 비어 있으면 착용할 수 있다 (EQUIP-REQ-003). */
    public static Set<EquipSlot> blocking(EquipmentType type, Set<EquipSlot> occupied) {
        var slots = EnumSet.copyOf(type.slots());
        slots.retainAll(occupied);
        return slots;
    }

    /**
     * 분류별 비용과 확률 (EQUIP-REQ-040~043). 수리와 인첸트 제거가 같은 값을 쓴다.
     *
     * @param fee         일반 비용(원)
     * @param premiumFee  프리미엄 이용자 비용(원)
     * @param treasury    국고 귀속액(원). 할인 여부와 관계없다
     * @param successRate 기본 성공률(%)
     * @param wearRate    실패했을 때 최대 내구도가 줄어들 확률(%)
     */
    public record Service(long fee, long premiumFee, long treasury, double successRate, double wearRate) {
        public Service {
            if (fee < 1 || premiumFee < 1 || premiumFee > fee || treasury < 0 || treasury > premiumFee) {
                throw new IllegalArgumentException("비용은 1 이상이고 국고 ≤ 프리미엄 ≤ 일반이어야 합니다: "
                        + treasury + "/" + premiumFee + "/" + fee);
            }
            if (!(successRate >= 0 && successRate <= 100 && wearRate >= 0 && wearRate <= 100)) {
                throw new IllegalArgumentException("확률은 0~100입니다: " + successRate + ", " + wearRate);
            }
        }

        public long fee(boolean premium) {
            return premium ? premiumFee : fee;
        }

        /** 화면 표시와 판정이 함께 쓰는 성공률(%). 버프는 %p로 더한다 (EQUIP-REQ-042·045). */
        public double successRate(double buff) {
            return Math.max(0, Math.min(100, successRate + buff));
        }

        /** 한 번 판정한다. 난수는 성공 여부에 하나, 실패했을 때만 감소 여부에 하나를 쓴다. */
        public Result roll(double buff, RandomGenerator random) {
            if (random.nextDouble() * 100 < successRate(buff)) {
                return Result.SUCCESS;
            }
            return random.nextDouble() * 100 < wearRate ? Result.WORN : Result.KEPT;
        }
    }

    /** 성공 / 실패했지만 내구도 유지 / 실패하고 최대 내구도 1 감소. */
    public enum Result { SUCCESS, KEPT, WORN }

    /** 휴대 장비가 실패 한 번에 잃는 최대 내구도: 처음 최대 내구도의 몇 %, 소수점 이하는 버리고 최소 1 (ENCH-REQ-032). */
    public static int loss(int original, double percent) {
        return Math.max(1, (int) Math.floor(original * percent / 100 + 1e-9));
    }

    public static EquipmentState repair(EquipmentState state, Result result) {
        return switch (result) {
            case SUCCESS -> state.repaired();
            case KEPT -> state;
            case WORN -> state.lessened(1);
        };
    }

    /**
     * 인첸트 제거. 실패하면 인첸트가 남는다 (EQUIP-REQ-041).
     *
     * @param loss 실패해서 줄어들 때의 양
     */
    public static EquipmentState removeEnchant(EquipmentState state, Result result, int loss) {
        return switch (result) {
            case SUCCESS -> state.withoutEnchant();
            case KEPT -> state;
            case WORN -> state.lessened(loss);
        };
    }

    /** 분류별 비용표가 모두 있는지 확인한다. 휴대 장비를 적지 않았으면 의류와 같다. */
    public static Map<EquipCategory, Service> checked(Map<EquipCategory, Service> services) {
        for (var category : List.of(EquipCategory.CLOTHING, EquipCategory.ACCESSORY)) {
            if (!services.containsKey(category)) {
                throw new IllegalArgumentException("수리 비용이 없는 분류입니다: " + category.label());
            }
        }
        var all = new EnumMap<>(services);
        all.putIfAbsent(EquipCategory.HANDHELD, services.get(EquipCategory.CLOTHING));
        return Map.copyOf(all);
    }
}
