package kr.shkworld.shktown.config.medical;

import kr.shkworld.shktown.core.medical.MedicalFees;
import org.bukkit.configuration.ConfigurationSection;

import java.util.Objects;

/**
 * {@code medical.yml} → 119 설정 (docs/specs/public/medical.md). 값은 모두 초안 기획서 값이며 설정이다. 잘못된 값은
 * {@link IllegalArgumentException}.
 *
 * @param agency               의료청 기관 ID ({@code civil-service.yml})
 * @param fees                 비용·분배
 * @param rejectCooldownMillis 거절 뒤 같은 대상 재신고 대기 (30초)
 * @param rescueMillis         AED 응급구조 시간 (10초)
 * @param rescueHealthPercent  구조 성공 회복량, 최대 체력 대비 % (20)
 * @param rescueMaxDistance    구조 중 대원이 대상에서 이만큼 멀어지면 취소 (블록)
 * @param aedItem              [의료] AED 아이템 ID (Graphics: 기존 {@code shktown:civil_aed} 재사용)
 */
public record MedicalConfig(String agency, MedicalFees fees, long rejectCooldownMillis, long rescueMillis,
                            double rescueHealthPercent, double rescueMaxDistance, String aedItem) {
    public MedicalConfig {
        Objects.requireNonNull(fees, "fees");
        if (agency == null || agency.isBlank() || aedItem == null || aedItem.isBlank()) {
            throw new IllegalArgumentException("agency·rescue.aed-item이 비어 있습니다");
        }
        if (rejectCooldownMillis < 0 || rescueMillis <= 0 || !(rescueHealthPercent > 0 && rescueHealthPercent <= 100)
                || !(rescueMaxDistance > 0)) {
            throw new IllegalArgumentException("119 시간·회복량·거리 값이 올바르지 않습니다");
        }
    }

    public static MedicalConfig parse(ConfigurationSection yaml) {
        var fees = new MedicalFees(
                yaml.getLong("fees.rescue", 30_000), yaml.getLong("fees.rescue-medic-share", 5_000),
                yaml.getLong("fees.treatment-low", 10_000), yaml.getLong("fees.treatment-low-medic-share", 2_000),
                yaml.getLong("fees.treatment-high", 5_000), yaml.getLong("fees.treatment-high-medic-share", 1_000),
                yaml.getDouble("fees.threshold-percent", 50), yaml.getBoolean("fees.threshold-is-low", false));
        return new MedicalConfig(yaml.getString("agency", "medical"), fees,
                yaml.getLong("reject-cooldown-seconds", 30) * 1000,
                yaml.getLong("rescue.seconds", 10) * 1000,
                yaml.getDouble("rescue.health-percent", 20),
                yaml.getDouble("rescue.max-distance", 3),
                yaml.getString("rescue.aed-item", "shktown:civil_aed"));
    }
}
