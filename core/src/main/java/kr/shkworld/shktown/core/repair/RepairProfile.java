package kr.shkworld.shktown.core.repair;

import java.util.EnumMap;
import java.util.Map;

/**
 * 시설 하나의 수리 규칙 (수리상인·스테이션·기관 NPC 각각). 요금표와 확률식의 모든 숫자가 여기 있고 하드코딩은 없다.
 * 화면 표시와 실제 판정이 같은 {@link #quote}를 쓴다 (REPAIR-REQ-011).
 *
 * @param id                 시설 종류 ID (station, merchant, agency 등)
 * @param greenMin           초록 하한(%)
 * @param yellowMin          노랑 하한(%)
 * @param fees               구간별 수리비(원). 모든 구간이 있어야 한다
 * @param successPercent     성공 확률(%)
 * @param destroyBasePercent 실패 시 파괴 확률의 기본(%), 누적 N마다 {@code N / destroyStep}씩 더한다
 * @param destroyStep        파괴 확률이 1 오르는 누적 성공 횟수 단위 (1 이상)
 * @param destroyMultiplier  파괴 확률 배수 (스테이션 1, 상인 2)
 * @param protectionAllowed  이 시설에서 보호권을 쓸 수 있는지 (전역 protection.enabled와 둘 다 켜져야 한다)
 */
public record RepairProfile(String id, int greenMin, int yellowMin, Map<RepairTier, Long> fees, int successPercent,
                            int destroyBasePercent, int destroyStep, int destroyMultiplier, boolean protectionAllowed) {
    /** 확률은 0.01% 단위 정수(만분율)로 계산한다. 소수 오차 없이 표와 맞추기 위해서다. */
    public static final int SCALE = 10_000;

    public RepairProfile {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("시설 ID가 비어 있습니다");
        }
        if (yellowMin < 1 || greenMin > 100 || yellowMin >= greenMin) {
            throw new IllegalArgumentException("구간 경계는 1 <= 노랑 < 초록 <= 100 이어야 합니다: " + yellowMin + ", " + greenMin);
        }
        if (successPercent < 0 || successPercent > 100) {
            throw new IllegalArgumentException("성공 확률은 0~100이어야 합니다: " + successPercent);
        }
        if (destroyBasePercent < 0 || destroyStep < 1 || destroyMultiplier < 0) {
            throw new IllegalArgumentException("파괴 확률 설정이 올바르지 않습니다");
        }
        var copy = new EnumMap<RepairTier, Long>(RepairTier.class);
        for (var tier : RepairTier.values()) {
            var fee = fees == null ? null : fees.get(tier);
            if (fee == null || fee < 0) {
                throw new IllegalArgumentException("수리비가 없거나 음수입니다: " + id + "." + tier.key());
            }
            copy.put(tier, fee);
        }
        fees = Map.copyOf(copy);
    }

    /** 누적 성공 횟수 n에서 "실패했을 때" 파괴 판정이 나올 확률(%), 100을 넘지 않는다 (REPAIR-REQ-033). */
    public int destroyPercent(long successCount) {
        if (successCount < 0) {
            throw new IllegalArgumentException("누적 성공 횟수는 0 이상이어야 합니다: " + successCount);
        }
        long p = destroyMultiplier * (destroyBasePercent + successCount / destroyStep);
        return (int) Math.min(100, p);
    }

    /**
     * 수리 견적. 이미 최대 내구도 이상이면 null (수리 대상 아님, 비용 없음 - REPAIR-REQ-002).
     *
     * @param protect 보호권을 쓰겠다고 골랐는지 (시설이 허용하지 않으면 꺼진 것으로 본다)
     */
    public RepairQuote quote(long current, long max, long successCount, boolean protect) {
        var tier = RepairTier.of(current, max, greenMin, yellowMin);
        if (tier == null) {
            return null;
        }
        int success = successPercent * (SCALE / 100);
        int p = destroyPercent(successCount);
        int destroy = (SCALE - success) * p / 100;
        int preserved = SCALE - success - destroy;
        boolean useProtection = protect && protectionAllowed;
        return new RepairQuote(tier, fees.get(tier), success, preserved, destroy, p, useProtection);
    }
}
