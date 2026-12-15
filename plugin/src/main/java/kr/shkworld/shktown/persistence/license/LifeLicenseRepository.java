package kr.shkworld.shktown.persistence.license;

import kr.shkworld.shktown.core.license.LicenseCategory;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.persistence.license.PlayerLicenseRepository;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class LifeLicenseRepository {
    public record Progress(int grade, int experience) {}

    /** byGrade: 등급 → 최대 경험치. floorGrade 이하 등급 가운데 byGrade에 없으면 floorCap(-1이면 없음). */
    private record Limit(Map<Integer, Integer> byGrade, int floorGrade, int floorCap) {}

    private static final int MAX_ATTEMPTS = 5;

    private final PlayerLicenseRepository ownership = new PlayerLicenseRepository();
    private final Map<LicenseType, Limit> limits = new ConcurrentHashMap<>();

    /**
     * 생활 자격이 없으면 지급한다. 이미 있으면 등급·경험치를 바꾸지 않는다.
     *
     * @return 이번 호출 전에 보유하지 않았던 자격이면 true (안내 문구를 실제 지급 결과와 맞추는 데 쓴다)
     */
    public boolean grantIfMissing(
            Connection connection,
            UUID playerId,
            LicenseType type,
            int initialGrade,
            int initialExperience
    ) throws SQLException {
        if (type.getCategory() != LicenseCategory.LIFE) {
            throw new IllegalArgumentException("생활 자격만 지급할 수 있습니다: " + type.getId());
        }
        if (initialGrade < 1 || initialGrade > 9 || initialExperience < 0) {
            throw new IllegalArgumentException(
                    "생활 자격의 시작 등급은 1~9, 시작 경험치는 0 이상이어야 합니다."
            );
        }
        if (connection.getAutoCommit()) {
            throw new IllegalStateException("생활 자격 지급은 트랜잭션 안에서 호출해야 합니다.");
        }

        boolean alreadyOwned = ownership.owns(connection, playerId, type);
        ownership.grantIfMissing(connection, playerId, type);

        String sql = """
            INSERT INTO life_license_progress
                (player_uuid, license_id, grade, experience)
            VALUES (?, ?, ?, ?)
            ON DUPLICATE KEY UPDATE grade = life_license_progress.grade
            """;

        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, playerId.toString());
            statement.setString(2, type.getId());
            statement.setInt(3, initialGrade);
            statement.setInt(4, initialExperience);
            statement.executeUpdate();
        }
        return !alreadyOwned;
    }

    public Optional<Progress> findProgress(Connection connection, UUID playerId, LicenseType type) throws SQLException {
        if (type.getCategory() != LicenseCategory.LIFE) {
            throw new IllegalArgumentException("생활 자격만 조회할 수 있습니다: " + type.getId());
        }

        String sql = """
                SELECT p.grade, p.experience
                FROM player_licenses l
                LEFT JOIN life_license_progress p
                  ON p.player_uuid = l.player_uuid
                 AND p.license_id = l.license_id
                WHERE l.player_uuid = ? AND l.license_id = ?
                """;

        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, playerId.toString());
            statement.setString(2, type.getId());

            try (var rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return Optional.empty();
                }

                int grade = rows.getInt("grade");
                if (rows.wasNull()) {
                    throw new SQLException("생활 자격의 성장 기록이 없습니다. player=" + playerId + ", license=" + type.getId());
                }

                return Optional.of(new Progress(grade, rows.getInt("experience")));
            }
        }
    }

    /** 라이센스 기록이 있으면 true. 상한에 걸려 실제 적립량이 0이어도 true다 (적립량은 {@link #grantExperience}). */
    public boolean addExperience(Connection connection, UUID playerId, LicenseType type, int experience)
            throws SQLException {
        return grantExperience(connection, playerId, type, experience) >= 0;
    }

    /**
     * 등급별 경험치 상한을 등록한다(서버 시작 시 승급 설정에서). 등급 → 그 등급에서 쌓을 수 있는 최대 경험치(= 다음 승급에
     * 필요한 경험치). 등록되지 않은 등급(최고 등급 등)은 상한이 없다. 다시 부르면 덮어쓴다.
     */
    public void limitExperience(LicenseType type, Map<Integer, Integer> maximumByGrade) {
        requireLife(type);
        var previous = limits.get(type);
        limits.put(type, new Limit(Map.copyOf(maximumByGrade), previous == null ? 0 : previous.floorGrade(),
                previous == null ? -1 : previous.floorCap()));
    }

    /** grade(숫자) 이하 등급 가운데 {@link #limitExperience}에 없는 등급의 상한 (도축 5급 15,000에서 정지). */
    public void limitExperienceAtOrBelow(LicenseType type, int grade, int cap) {
        requireLife(type);
        if (cap < 0) {
            throw new IllegalArgumentException("경험치 상한은 0 이상이어야 합니다: " + cap);
        }
        var previous = limits.get(type);
        limits.put(type, new Limit(previous == null ? Map.of() : previous.byGrade(), grade, cap));
    }

    /** 이 등급에서 쌓을 수 있는 최대 경험치. 상한이 없으면 -1. */
    public int experienceLimit(LicenseType type, int grade) {
        var limit = limits.get(type);
        if (limit == null) {
            return -1;
        }
        var maximum = limit.byGrade().get(grade);
        if (maximum != null) {
            return maximum;
        }
        return limit.floorCap() >= 0 && grade <= limit.floorGrade() ? limit.floorCap() : -1;
    }

    /**
     * 현재 등급의 상한까지만 경험치를 적립하고 실제 적립량을 돌려준다. 요청량보다 남은 양이 적으면 남은 양만, 이미 상한이면
     * 0이다. 이미 상한을 넘은 값(설정 변경·관리자 설정)은 줄이지 않는다. 라이센스 기록이 없으면 -1.
     * 읽은 등급·경험치가 그대로일 때만 더하는 조건부 UPDATE라 동시 적립에서도 상한을 넘지 않는다(바뀌었으면 다시 읽는다).
     */
    public int grantExperience(Connection connection, UUID playerId, LicenseType type, int experience)
            throws SQLException {
        if (type.getCategory() != LicenseCategory.LIFE || experience <= 0) {
            throw new IllegalArgumentException("생활 라이센스에는 양수 경험치만 지급할 수 있습니다.");
        }
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            Progress current;
            // 잠금 읽기: 트랜잭션 안이면 커밋까지 행을 잠그고(경합 없음), 자동 커밋이어도 최신 커밋 값을 읽는다
            // (REPEATABLE READ의 일반 SELECT는 같은 스냅숏을 다시 읽어 재시도가 무의미해진다)
            try (var statement = connection.prepareStatement(
                    "SELECT grade, experience FROM life_license_progress WHERE player_uuid = ? AND license_id = ? FOR UPDATE")) {
                statement.setString(1, playerId.toString());
                statement.setString(2, type.getId());
                try (var rows = statement.executeQuery()) {
                    if (!rows.next()) {
                        return -1;
                    }
                    current = new Progress(rows.getInt("grade"), rows.getInt("experience"));
                }
            }
            int granted = grantable(experienceLimit(type, current.grade()), current.experience(), experience);
            if (granted == 0) {
                return 0;
            }
            try (var statement = connection.prepareStatement("""
                    UPDATE life_license_progress SET experience = experience + ?
                    WHERE player_uuid = ? AND license_id = ? AND grade = ? AND experience = ?
                    """)) {
                statement.setInt(1, granted);
                statement.setString(2, playerId.toString());
                statement.setString(3, type.getId());
                statement.setInt(4, current.grade());
                statement.setInt(5, current.experience());
                if (statement.executeUpdate() == 1) {
                    return granted;
                }
            }
        }
        throw new SQLException("경험치 적립이 동시 변경으로 " + MAX_ATTEMPTS + "번 실패했습니다: " + playerId + " " + type.getId());
    }

    /** 상한(-1이면 없음)과 현재 경험치로 이번에 적립할 양. 이미 상한 이상이면 0. */
    static int grantable(int limit, int current, int requested) {
        if (limit < 0) {
            return requested;
        }
        return (int) Math.max(0, Math.min((long) requested, (long) limit - current));
    }

    private static void requireLife(LicenseType type) {
        if (type.getCategory() != LicenseCategory.LIFE) {
            throw new IllegalArgumentException("생활 라이센스만 경험치 상한을 둘 수 있습니다: " + type.getId());
        }
    }

    /**
     * 승급 조건부 UPDATE: 현재 등급이 grade이고 경험치가 requiredExperience 이상일 때만 한 등급 올리고(숫자 1 감소)
     * 경험치를 0으로 만든다. 조건이 어긋나면 0행이며 false다. 정상 승급과 관리자 승급 확정이 같은 메서드를 쓴다 (economy.md 7.7.5).
     */
    public boolean promote(Connection connection, UUID playerId, LicenseType type, int grade, int requiredExperience)
            throws SQLException {
        if (type.getCategory() != LicenseCategory.LIFE) {
            throw new IllegalArgumentException("생활 자격만 승급할 수 있습니다: " + type.getId());
        }
        String sql = """
                UPDATE life_license_progress SET grade = grade - 1, experience = 0
                WHERE player_uuid = ? AND license_id = ? AND grade = ? AND experience >= ?
                """;
        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, playerId.toString());
            statement.setString(2, type.getId());
            statement.setInt(3, grade);
            statement.setInt(4, requiredExperience);
            return statement.executeUpdate() == 1;
        }
    }
}
