package kr.shkworld.shktown.config.medical;

import kr.shkworld.shktown.core.medical.MedicalFees;
import kr.shkworld.shktown.core.medical.UniformSpeed;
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
 * @param treatment            일반 치료 (MEDICAL-REQ-010)
 * @param uniform              119 근무복 이동속도 (기획서 다.⑤, 수치 [임시]). 서버 파일은 JAR 기본값을 물려받으므로
 *                             절을 지워도 기본 수치로 켜진다. 끄려면 {@code speed-by-pieces} 값을 모두 0으로 둔다
 */
public record MedicalConfig(String agency, MedicalFees fees, long rejectCooldownMillis, long rescueMillis,
                            double rescueHealthPercent, double rescueMaxDistance, String aedItem,
                            Treatment treatment, UniformSpeed uniform) {
    /**
     * 일반 치료 설정 (기획서 자).
     *
     * @param offerMillis   제안 유효 시간 (10초)
     * @param millis        치료 시간 (5초)
     * @param maxDistance   제안·수락·치료 중 구급대원과 환자 사이 최대 거리 (블록) [임시]
     * @param moveTolerance 치료 중 구급대원이 시작 위치에서 이만큼 움직이면 취소 (블록) [임시]
     * @param syringeItem   [의료] 주사기 아이템 ID (Graphics: {@code shktown:medical_syringe_119})
     * @param offerCommands 제안 때 콘솔로 실행할 명령 ({player}=환자). 치료 제안 화면을 여는 훅
     */
    public record Treatment(long offerMillis, long millis, double maxDistance, double moveTolerance,
                            String syringeItem, java.util.List<String> offerCommands) {
        public Treatment {
            offerCommands = java.util.List.copyOf(offerCommands);
            if (offerMillis <= 0 || millis <= 0 || !(maxDistance > 0) || !(moveTolerance > 0)
                    || syringeItem == null || syringeItem.isBlank()) {
                throw new IllegalArgumentException("treatment 시간·거리·주사기 값이 올바르지 않습니다");
            }
        }
    }

    public MedicalConfig {
        Objects.requireNonNull(fees, "fees");
        Objects.requireNonNull(treatment, "treatment");
        Objects.requireNonNull(uniform, "uniform");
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
                yaml.getString("rescue.aed-item", "shktown:civil_aed"),
                new Treatment(yaml.getLong("treatment.offer-seconds", 10) * 1000,
                        yaml.getLong("treatment.seconds", 5) * 1000,
                        yaml.getDouble("treatment.max-distance", 4),
                        yaml.getDouble("treatment.move-tolerance", 0.5),
                        yaml.getString("treatment.syringe-item", "shktown:medical_syringe_119"),
                        yaml.getStringList("treatment.offer-commands")),
                yaml.isConfigurationSection("uniform")
                        ? new UniformSpeed(new java.util.LinkedHashSet<>(yaml.getStringList("uniform.items")),
                                yaml.getDoubleList("uniform.speed-by-pieces"))
                        : UniformSpeed.NONE);
    }
}
