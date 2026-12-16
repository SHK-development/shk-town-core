package kr.shkworld.shktown.core.health;

import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 서버 공통 가상 체력 규칙 (POLICIES-POL-048, health.yml).
 *
 * @param damageScale    바닐라 피해(반 칸 = 1) → 가상 체력 환산 배율 [임시값]
 * @param regen          자연 회복 (배고픔 가득일 때 상한까지)
 * @param regenVital     자연 회복 조건 능력치 ID (가득 차 있어야 회복)
 * @param reviveHealth   병원 부활 체력 [임시값]
 * @param faintBlocks    기절 중 막는 행동 (설정으로 항목별 켜고 끔)
 * @param heals          회복 수단 (아이템 연동은 의료 작업)
 */
public record HealthRules(int max, double damageScale, HealRule regen, double regenPerSecond, String regenVital,
                          FaintRules faint, double reviveHealth, Set<FaintBlock> faintBlocks, Map<String, HealRule> heals) {
    public enum FaintBlock { CHAT, MOVE, ATTACK, WORK, ITEM_USE }

    public HealthRules {
        if (max <= 0 || !(damageScale > 0) || !(regenPerSecond >= 0) || !(reviveHealth > 0) || reviveHealth > max) {
            throw new IllegalArgumentException("체력 규칙 값이 올바르지 않습니다: 최대 " + max + ", 배율 " + damageScale
                    + ", 회복 " + regenPerSecond + "/초, 부활 " + reviveHealth);
        }
        Objects.requireNonNull(regen);
        Objects.requireNonNull(regenVital);
        Objects.requireNonNull(faint);
        faintBlocks = faintBlocks.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(faintBlocks));
        heals = Map.copyOf(heals);
    }

    /** 바닐라 최종 피해를 가상 체력 피해로. */
    public double scale(double vanillaDamage) {
        return Math.max(0, vanillaDamage) * damageScale;
    }

    /** 한 틱(초) 자연 회복 뒤 값. 상한(최대의 regen.capRatio) 이상이면 그대로. */
    public double regenerate(double current, double seconds) {
        return HealRule.heal(current, regenPerSecond * seconds, regen.cap(max));
    }

    public boolean blocks(FaintBlock block) {
        return faintBlocks.contains(block);
    }
}
