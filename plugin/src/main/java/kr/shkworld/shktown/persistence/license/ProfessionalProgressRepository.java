package kr.shkworld.shktown.persistence.license;

import kr.shkworld.shktown.core.license.ExperienceEdit;
import kr.shkworld.shktown.core.license.LicenseCategory;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.license.ProfessionalGrade;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 전문 라이선스 등급·경험치 (professional_license_progress). 성장 기록은 해제 뒤에도 남고 재취득 시 이어진다
 * (POLICIES-POL-018). 보유(자격증 소유)는 player_licenses, 장착은 active_professional_licenses.
 */
public final class ProfessionalProgressRepository {
    /** owned: 현재 보유(구매·지급 후 해제 전), active: 장착 중. */
    public record Progress(ProfessionalGrade grade, int experience, boolean owned, boolean active) {}

    private static final int MAX_ATTEMPTS = 5;

    private final Map<LicenseType, Map<ProfessionalGrade, Integer>> limits = new ConcurrentHashMap<>();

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

    /** 이 라이센스를 살 이력이 있는가 ({@link LicenseType#requiredHistory()}). 성장 기록은 라이센스를 해제해도 남는다. */
    public boolean historyMet(Connection c, UUID playerId, LicenseType type) throws SQLException {
        var required = type.requiredHistory();
        return required.isEmpty() || find(c, playerId, required.get()).isPresent();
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

    /** 장착 중일 때만 경험치를 더한다. 장착하지 않았으면 false (활동 불가와 같다). 상한에 걸려 적립량이 0이어도 true. */
    public boolean addExperience(Connection c, UUID playerId, LicenseType type, int experience) throws SQLException {
        return grantExperience(c, playerId, type, experience) >= 0;
    }

    /**
     * 등급별 경험치 상한을 등록한다(서버 시작 시 승급 설정에서). 등급 → 그 등급에서 쌓을 수 있는 최대 경험치(= 다음 승급에
     * 필요한 경험치). 등록되지 않은 등급(1급 등)은 상한이 없다.
     */
    public void limitExperience(LicenseType type, Map<ProfessionalGrade, Integer> maximumByGrade) {
        requireProfessional(type);
        limits.put(type, Map.copyOf(maximumByGrade));
    }

    /** 이 등급에서 쌓을 수 있는 최대 경험치. 상한이 없으면 -1. */
    public int experienceLimit(LicenseType type, ProfessionalGrade grade) {
        var maximum = limits.getOrDefault(type, Map.of()).get(grade);
        return maximum == null ? -1 : maximum;
    }

    /** 현재 등급 상한을 넘은 전문 경험치 기록 하나 (보정 대상). */
    public record OverLimit(UUID player, LicenseType type, ProfessionalGrade grade, int experience, int limit) {}

    /** 등록된 상한을 넘은 전문 경험치 기록 (읽기만, 장착 여부와 무관). 생활과 같은 보정 정책 (2026-12-16). */
    public java.util.List<OverLimit> findOverLimit(Connection c) throws SQLException {
        var found = new java.util.ArrayList<OverLimit>();
        for (var entry : limits.entrySet()) {
            for (var limit : entry.getValue().entrySet()) {
                try (var statement = c.prepareStatement("""
                        SELECT player_uuid, experience FROM professional_license_progress
                        WHERE license_id = ? AND grade_code = ? AND experience > ? ORDER BY player_uuid
                        """)) {
                    statement.setString(1, entry.getKey().getId());
                    statement.setString(2, limit.getKey().code());
                    statement.setInt(3, limit.getValue());
                    try (var rows = statement.executeQuery()) {
                        while (rows.next()) {
                            found.add(new OverLimit(UUID.fromString(rows.getString("player_uuid")), entry.getKey(),
                                    limit.getKey(), rows.getInt("experience"), limit.getValue()));
                        }
                    }
                }
            }
        }
        return found;
    }

    /** 찾은 값 그대로일 때만 상한으로 낮춘다 (반복 실행 안전, 등급 변경 없음). */
    public boolean clampToLimit(Connection c, OverLimit row) throws SQLException {
        try (var statement = c.prepareStatement("""
                UPDATE professional_license_progress SET experience = ?
                WHERE player_uuid = ? AND license_id = ? AND grade_code = ? AND experience = ? AND experience > ?
                """)) {
            statement.setInt(1, row.limit());
            statement.setString(2, row.player().toString());
            statement.setString(3, row.type().getId());
            statement.setString(4, row.grade().code());
            statement.setInt(5, row.experience());
            statement.setInt(6, row.limit());
            return statement.executeUpdate() == 1;
        }
    }

    /**
     * 장착 중일 때만 현재 등급의 상한까지 경험치를 적립하고 실제 적립량을 돌려준다(이미 상한이면 0). 장착하지 않았거나
     * 기록이 없으면 -1. 생활 라이센스({@link LifeLicenseRepository#grantExperience})와 같은 조건부 UPDATE 방식이다.
     */
    public int grantExperience(Connection c, UUID playerId, LicenseType type, int experience) throws SQLException {
        requireProfessional(type);
        if (experience < 0) {
            throw new IllegalArgumentException("경험치는 음수일 수 없습니다.");
        }
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            // 잠금 읽기로 최신 값을 읽는다 (LifeLicenseRepository#grantExperience와 같은 이유)
            ProfessionalGrade grade;
            int current;
            try (var statement = c.prepareStatement("""
                    SELECT grade_code, experience FROM professional_license_progress
                    WHERE player_uuid = ? AND license_id = ? FOR UPDATE
                    """)) {
                statement.setString(1, playerId.toString());
                statement.setString(2, type.getId());
                try (var rows = statement.executeQuery()) {
                    if (!rows.next()) {
                        return -1;
                    }
                    grade = ProfessionalGrade.ofCode(rows.getString("grade_code"));
                    current = rows.getInt("experience");
                }
            }
            if (!isActive(c, playerId, type)) {
                return -1;
            }
            var progress = new Progress(grade, current, true, true);
            int granted = LifeLicenseRepository.grantable(experienceLimit(type, progress.grade()), progress.experience(),
                    experience);
            if (granted == 0) {
                return 0;
            }
            String sql = """
                    UPDATE professional_license_progress SET experience = experience + ?
                    WHERE player_uuid = ? AND license_id = ? AND grade_code = ? AND experience = ?
                      AND EXISTS (SELECT 1 FROM active_professional_licenses a
                                  WHERE a.player_uuid = ? AND a.license_id = ?)
                    """;
            try (var statement = c.prepareStatement(sql)) {
                statement.setInt(1, granted);
                statement.setString(2, playerId.toString());
                statement.setString(3, type.getId());
                statement.setString(4, progress.grade().code());
                statement.setInt(5, progress.experience());
                statement.setString(6, playerId.toString());
                statement.setString(7, type.getId());
                if (statement.executeUpdate() == 1) {
                    return granted;
                }
            }
        }
        throw new SQLException("전문 경험치 적립이 동시 변경으로 " + MAX_ATTEMPTS + "번 실패했습니다: " + playerId + " "
                + type.getId());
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

    /**
     * 관리자 등급 설정: 등급을 정한 값으로 바꾸고 경험치를 0으로 한다 (승급처럼 비누적). 같은 트랜잭션 안에서 바꾸기 전 값을
     * 잠가 읽어 돌려준다. 성장 기록이 없으면 아무것도 바꾸지 않고 빈 값이다 (보유 여부는 보지 않는다: {@code /shkpro grant}가
     * 먼저다). 등급 이름·범위 확인은 호출자가 한다.
     */
    public Optional<Progress> setGrade(Connection c, UUID playerId, LicenseType type, ProfessionalGrade grade)
            throws SQLException {
        requireProfessional(type);
        try (var read = c.prepareStatement("""
                SELECT grade_code, experience FROM professional_license_progress
                WHERE player_uuid = ? AND license_id = ? FOR UPDATE
                """)) {
            read.setString(1, playerId.toString());
            read.setString(2, type.getId());
            try (var rows = read.executeQuery()) {
                if (!rows.next()) {
                    return Optional.empty();
                }
                var previous = new Progress(ProfessionalGrade.ofCode(rows.getString(1)), rows.getInt(2),
                        owns(c, playerId, type), isActive(c, playerId, type));
                try (var update = c.prepareStatement("""
                        UPDATE professional_license_progress SET grade_code = ?, experience = 0
                        WHERE player_uuid = ? AND license_id = ?
                        """)) {
                    update.setString(1, grade.code());
                    update.setString(2, playerId.toString());
                    update.setString(3, type.getId());
                    update.executeUpdate();
                }
                return Optional.of(previous);
            }
        }
    }

    /**
     * 관리자 경험치 조정: 등급은 두고 경험치만 바꾼다. 결과는 0과 그 등급의 상한 사이다. 장착 여부는 보지 않는다. 성장 기록이
     * 없으면 아무것도 바꾸지 않고 빈 값이다. 트랜잭션 안에서 부른다.
     */
    public Optional<ExperienceEdit.Change> editExperience(Connection c, UUID playerId, LicenseType type,
                                                          ExperienceEdit edit) throws SQLException {
        requireProfessional(type);
        ProfessionalGrade grade;
        int before;
        try (var read = c.prepareStatement("""
                SELECT grade_code, experience FROM professional_license_progress
                WHERE player_uuid = ? AND license_id = ? FOR UPDATE
                """)) {
            read.setString(1, playerId.toString());
            read.setString(2, type.getId());
            try (var rows = read.executeQuery()) {
                if (!rows.next()) {
                    return Optional.empty();
                }
                grade = ProfessionalGrade.ofCode(rows.getString(1));
                before = rows.getInt(2);
            }
        }
        int limit = experienceLimit(type, grade);
        int after = edit.apply(before, limit);
        try (var update = c.prepareStatement(
                "UPDATE professional_license_progress SET experience = ? WHERE player_uuid = ? AND license_id = ?")) {
            update.setInt(1, after);
            update.setString(2, playerId.toString());
            update.setString(3, type.getId());
            update.executeUpdate();
        }
        return Optional.of(new ExperienceEdit.Change(grade.label(), before, after, limit));
    }

    /**
     * 장착하지 않은 전문 라이센스의 보유만 거둔다. 성장 기록은 해제와 같이 남는다 (POLICIES-POL-018). 장착 중이거나 보유하지
     * 않았으면 false. 장착 중인 것은 {@code ProfessionalLicenseService#relinquish}가 거둔다.
     */
    public boolean revokeUnequipped(Connection c, UUID playerId, LicenseType type) throws SQLException {
        requireProfessional(type);
        if (isActive(c, playerId, type)) {
            return false;
        }
        try (var delete = c.prepareStatement("DELETE FROM player_licenses WHERE player_uuid = ? AND license_id = ?")) {
            delete.setString(1, playerId.toString());
            delete.setString(2, type.getId());
            return delete.executeUpdate() == 1;
        }
    }

    private static boolean isActive(Connection c, UUID playerId, LicenseType type) throws SQLException {
        try (var statement = c.prepareStatement(
                "SELECT 1 FROM active_professional_licenses WHERE player_uuid = ? AND license_id = ?")) {
            statement.setString(1, playerId.toString());
            statement.setString(2, type.getId());
            try (var rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    private static void requireProfessional(LicenseType type) {
        if (type.getCategory() != LicenseCategory.PROFESSIONAL) {
            throw new IllegalArgumentException("전문 라이선스가 아닙니다: " + type.getId());
        }
    }
}
