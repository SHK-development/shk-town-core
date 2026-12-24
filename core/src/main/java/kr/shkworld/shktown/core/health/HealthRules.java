package kr.shkworld.shktown.core.health;

import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 서버 공통 가상 체력 규칙 (POLICIES-POL-048, health.yml).
 *
 * @param damageScale    바닐라 피해(반 칸 = 1) → 가상 체력 환산 배율 [임시값]
 * @param regen          자연 회복 (VITAL-REQ-004: 배고픔·목마름 80 이상, 10초마다 1, 30까지)
 * @param reviveHealth   병원 부활 체력 (VITAL-REQ-002: 100)
 * @param faintBlocks    기절 중 막는 행동 (설정으로 항목별 켜고 끔)
 * @param heals          회복 수단 (아이템 연동은 의료 작업)
 * @param weapons        무기별 1타 피해 표 (VITAL-REQ-001, 연결 보류)
 */
public record HealthRules(int max, double damageScale, NaturalRegen regen, FaintRules faint, double reviveHealth,
                          Set<FaintBlock> faintBlocks, Map<String, HealRule> heals, WeaponDamage weapons) {
    public enum FaintBlock { CHAT, MOVE, ATTACK, WORK, ITEM_USE }

    public HealthRules {
        if (max <= 0 || !(damageScale > 0) || !(reviveHealth > 0) || reviveHealth > max) {
            throw new IllegalArgumentException("체력 규칙 값이 올바르지 않습니다: 최대 " + max + ", 배율 " + damageScale
                    + ", 부활 " + reviveHealth);
        }
        Objects.requireNonNull(regen);
        Objects.requireNonNull(weapons);
        if (regen.cap() > max) {
            throw new IllegalArgumentException("자연 회복 상한이 최대 체력보다 큽니다: " + regen.cap() + " > " + max);
        }
        Objects.requireNonNull(faint);
        faintBlocks = faintBlocks.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(faintBlocks));
        heals = Map.copyOf(heals);
    }

    /** 바닐라 최종 피해를 가상 체력 피해로. */
    /** 서버 난이도 (Bukkit Difficulty와 같은 이름). */
    public enum Difficulty { PEACEFUL, EASY, NORMAL, HARD }

    /**
     * 난이도 보정을 받은 바닐라 피해를 보통 난이도 값으로 되돌린다. 가상 체력 피해는 서버 난이도와 무관하다(개발자 결정
     * 2026-12-17, 보통 기준). 바닐라(Player 피해 처리)는 난이도 영향 피해에 easy {@code min(d/2+1, d)}, hard {@code d×1.5}를
     * 적용한 뒤 피해 이벤트를 부른다. 평화로움은 피해가 0이 되어 되돌릴 수 없으므로 그대로 둔다.
     */
    public static double normalDifficulty(double scaled, Difficulty difficulty) {
        if (!(scaled > 0)) {
            return Math.max(0, scaled);
        }
        return switch (difficulty) {
            case EASY -> scaled < 2 ? scaled : (scaled - 1) * 2; // d<2면 min이 d 그대로, 아니면 d/2+1
            case HARD -> scaled / 1.5;
            case NORMAL, PEACEFUL -> scaled;
        };
    }

    public double scale(double vanillaDamage) {
        return Math.max(0, vanillaDamage) * damageScale;
    }

    /** 되돌린 자리로 맞추는 이동인가: 옆으로는 한 발짝도 안 되고, 아래로는 한 번에 떨어지는 만큼만. 이동량(블록)으로 본다. */
    public static boolean sameSpot(double dx, double dy, double dz) {
        return dx * dx + dz * dz < 0.25 * 0.25 && dy < 0.25 && dy > -4;
    }

    public boolean blocks(FaintBlock block) {
        return faintBlocks.contains(block);
    }
}
