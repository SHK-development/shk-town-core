package kr.shkworld.shktown.persistence.license;

import kr.shkworld.shktown.core.license.LicenseCategory;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.license.ProfessionalGrade;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

/**
 * 전문 라이선스 등급·경험치 (professional_license_progress). 성장 기록은 해제 뒤에도 남고 재취득 시 이어진다
 * (POLICIES-POL-018). 보유(자격증 소유)는 player_licenses, 장착은 active_professional_licenses.
 */
public final class ProfessionalProgressRepository {
    /** owned: 현재 보유(구매·지급 후 해제 전), active: 장착 중. */
    public record Progress(ProfessionalGrade grade, int experience, boolean owned, boolean active) {}

    public Optional<Progress> find(Connection c, UUID playerId, LicenseType type) throws SQLException {
        requireProfessional(type);
        String sql = """
                SELECT p.grade_code, p.experience,
                       (SELECT 1 FROM player_licenses o WHERE o.player_uuid = p.player_uuid AND o.license_id = p.license_id) AS owned,
                       (SELECT 1 FROM active_professional_licenses a WHERE a.player_uuid = p.player_uuid AND a.license_id = p.license_id) AS active
                FROM professional_license_progress p
                WHERE p.player_uuid = ? AND p.license_id = ?
                """;
        try (var statement = c.prepareStatement(sql)) {
            statement.setString(1, playerId.toString());
            statement.setString(2, type.getId());
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return Optional.empty();
                }
                return Optional.of(new Progress(ProfessionalGrade.ofCode(rows.getString("grade_code")),
                        rows.getInt("experience"), rows.getObject("owned") != null, rows.getObject("active") != null));
            }
        }
    }

    public boolean owns(Connection c, UUID playerId, LicenseType type) throws SQLException {
        requireProfessional(type);
        try (var statement = c.prepareStatement(
                "SELECT 1 FROM player_licenses WHERE player_uuid = ? AND license_id = ?")) {
            statement.setString(1, playerId.toString());
            statement.setString(2, type.getId());
            try (var rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    /**
     * 보유를 기록하고 성장 기록이 없을 때만 3급·0 XP로 만든다 (재취득은 기존 등급·경험치 유지). 이미 보유하면 바뀌지 않는다.
     *
     * @return 새로 보유하게 됐으면 true
     */
    public boolean grant(Connection c, UUID playerId, LicenseType type) throws SQLException {
        requireProfessional(type);
        boolean added;
        try (var statement = c.prepareStatement("""
                INSERT INTO player_licenses (player_uuid, license_id)
                VALUES (?, ?)
                ON DUPLICATE KEY UPDATE license_id = player_licenses.license_id
                """)) {
            statement.setString(1, playerId.toString());
            statement.setString(2, type.getId());
            // MySQL은 새 행 1, 변화 없는 중복 0을 돌려준다. H2(MySQL 모드)와 차이가 있을 수 있어 미리 확인한다.
            added = !owns(c, playerId, type);
            statement.executeUpdate();
        }
        try (var statement = c.prepareStatement("""
                INSERT INTO professional_license_progress (player_uuid, license_id, grade_code, experience)
                VALUES (?, ?, 'grade_3', 0)
                ON DUPLICATE KEY UPDATE license_id = professional_license_progress.license_id
                """)) {
            statement.setString(1, playerId.toString());
            statement.setString(2, type.getId());
            statement.executeUpdate();
        }
        return added;
    }

    /** 장착 중일 때만 경험치를 더한다. 장착하지 않았으면 false (활동 불가와 같다). */
    public boolean addExperience(Connection c, UUID playerId, LicenseType type, int experience) throws SQLException {
        requireProfessional(type);
        if (experience < 0) {
            throw new IllegalArgumentException("경험치는 음수일 수 없습니다.");
        }
        String sql = """
                UPDATE professional_license_progress SET experience = experience + ?
                WHERE player_uuid = ? AND license_id = ?
                  AND EXISTS (SELECT 1 FROM active_professional_licenses a
                              WHERE a.player_uuid = ? AND a.license_id = ?)
                """;
        try (var statement = c.prepareStatement(sql)) {
            statement.setInt(1, experience);
            statement.setString(2, playerId.toString());
            statement.setString(3, type.getId());
            statement.setString(4, playerId.toString());
            statement.setString(5, type.getId());
            return statement.executeUpdate() == 1;
        }
    }

    /**
     * 조건부 승급: 현재 등급 번호가 gradeNumber이고 경험치가 requiredExperience 이상이며 보유 중일 때만 한 단계 올리고
     * 경험치를 0으로 한다 (기획: 승급 시 이전 등급 경험치 초기화). 조건이 어긋나면 false.
     */
    public boolean promote(Connection c, UUID playerId, LicenseType type, int gradeNumber, int requiredExperience)
            throws SQLException {
        requireProfessional(type);
        var from = ProfessionalGrade.ofNumber(gradeNumber);
        var to = from.next().orElseThrow(() -> new IllegalArgumentException("1급은 더 승급할 수 없습니다."));
        String sql = """
                UPDATE professional_license_progress SET grade_code = ?, experience = 0
                WHERE player_uuid = ? AND license_id = ? AND grade_code = ? AND experience >= ?
                  AND EXISTS (SELECT 1 FROM player_licenses o WHERE o.player_uuid = ? AND o.license_id = ?)
                """;
        try (var statement = c.prepareStatement(sql)) {
            statement.setString(1, to.code());
            statement.setString(2, playerId.toString());
            statement.setString(3, type.getId());
            statement.setString(4, from.code());
            statement.setInt(5, requiredExperience);
            statement.setString(6, playerId.toString());
            statement.setString(7, type.getId());
            return statement.executeUpdate() == 1;
        }
    }

    private static void requireProfessional(LicenseType type) {
        if (type.getCategory() != LicenseCategory.PROFESSIONAL) {
            throw new IllegalArgumentException("전문 라이선스가 아닙니다: " + type.getId());
        }
    }
}
