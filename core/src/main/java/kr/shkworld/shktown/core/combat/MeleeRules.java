package kr.shkworld.shktown.core.combat;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.UUID;

/**
 * 근접 공격 규칙 (데미지·회복량 정리표, 2026-12-09). 구분별 고정 피해와 공통 공격 간격.
 * 바닐라 크리티컬·휩쓸기·쿨다운 비례 피해는 쓰지 않는다. 표에 없는 아이템(바닐라 무기 등)은 피해를 건드리지 않는다.
 *
 * @param intervalTicks 모든 근접 공격 사이의 최소 간격 (10틱 = 0.5초)
 * @param damage        구분별 피해
 * @param prefixes      CraftEngine 아이템 ID 접두사 → 구분 (긴 접두사 우선)
 */
public record MeleeRules(int intervalTicks, Map<Kind, Double> damage, Map<String, Kind> prefixes) {
    public enum Kind { FIST, TOOL, KNIFE, DAGGER }

    public MeleeRules {
        if (intervalTicks < 0) {
            throw new IllegalArgumentException("공격 간격은 0 이상입니다: " + intervalTicks);
        }
        for (var kind : Kind.values()) {
            Double value = damage.get(kind);
            if (value == null || value < 0) {
                throw new IllegalArgumentException("근접 피해가 없거나 음수입니다: " + kind);
            }
        }
        damage = new EnumMap<>(damage);
        prefixes = new LinkedHashMap<>(prefixes);
    }

    /** 빈 손은 주먹, 표에 등록된 아이템 ID는 해당 구분, 그 밖의 아이템은 비어 있다 (피해를 건드리지 않음). */
    public OptionalDouble damageFor(boolean emptyHand, String itemId) {
        if (emptyHand) {
            return OptionalDouble.of(damage.get(Kind.FIST));
        }
        Kind best = null;
        int length = -1;
        for (var entry : prefixes.entrySet()) {
            if (itemId.startsWith(entry.getKey()) && entry.getKey().length() > length) {
                best = entry.getValue();
                length = entry.getKey().length();
            }
        }
        return best == null ? OptionalDouble.empty() : OptionalDouble.of(damage.get(best));
    }

    /** 플레이어별 공격 간격. 아이템 교체와 무관하게 플레이어 기준이라 우회할 수 없다. 메인 스레드에서만 쓴다. */
    public static final class Gate {
        private final int interval;
        private final Map<UUID, Long> last = new java.util.HashMap<>();

        public Gate(int interval) {
            this.interval = interval;
        }

        /** 이번 틱에 공격할 수 있으면 true이고 시각을 기록한다. 간격 안이면 false (기록 안 함). */
        public boolean allow(UUID player, long tick) {
            Long previous = last.get(player);
            if (previous != null && tick - previous < interval) {
                return false;
            }
            last.put(player, tick);
            return true;
        }

        public void forget(UUID player) {
            last.remove(player);
        }
    }
}
