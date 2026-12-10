package kr.shkworld.shktown.persistence.license;

import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.license.ProfessionalGrade;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;

/**
 * 승급·구매 거래(PromotionService, PromotionRecovery)가 라이선스 종류와 관계없이 쓰는 발급·승급. 생활은 숫자 등급
 * (9~1), 전문은 {@link ProfessionalGrade#number()}(3급=5 … 1급=1)로 같은 "grade → grade−1" 규칙을 쓴다.
 */
public final class LicenseProgressStore {
    private final LifeLicenseRepository life;
    private final ProfessionalProgressRepository professional;

    public LicenseProgressStore(LifeLicenseRepository life, ProfessionalProgressRepository professional) {
        this.life = life;
        this.professional = professional;
    }

    /** 구매 대상으로서 이미 보유 중인가 (생활: 진행 기록 존재, 전문: 자격 보유. 해제 뒤 남은 전문 성장 기록은 보유가 아니다). */
    public boolean owns(Connection c, UUID playerId, LicenseType type) throws SQLException {
        return switch (type.getCategory()) {
            case LIFE -> life.findProgress(c, playerId, type).isPresent();
            case PROFESSIONAL -> professional.owns(c, playerId, type);
        };
    }

    /** 미보유일 때 발급한다. 생활은 grade급·0 XP, 전문은 기존 성장 기록이 있으면 이어서, 없으면 3급. */
    public void grant(Connection c, UUID playerId, LicenseType type, int grade) throws SQLException {
        switch (type.getCategory()) {
            case LIFE -> life.grantIfMissing(c, playerId, type, grade, 0);
            case PROFESSIONAL -> professional.grant(c, playerId, type);
        }
    }

    public boolean promote(Connection c, UUID playerId, LicenseType type, int grade, int requiredExperience)
            throws SQLException {
        return switch (type.getCategory()) {
            case LIFE -> life.promote(c, playerId, type, grade, requiredExperience);
            case PROFESSIONAL -> professional.promote(c, playerId, type, grade, requiredExperience);
        };
    }
}
