package kr.shkworld.shktown.persistence.license;

import kr.shkworld.shktown.core.license.LicenseType;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;

public final class PlayerLicenseRepository {
    /** {@link #deleteAll}이 지운 행 수. */
    public record Removed(int life, int professional, int equipped, int owned) {
        public boolean none() {
            return life + professional + equipped + owned == 0;
        }
    }

    /**
     * 개발 서버의 계정 초기화용: 플레이어의 생활·전문 성장 기록, 전문 장착, 보유 기록을 모두 지운다. 외래 키 순서대로(장착 →
     * 생활 성장 → 전문 성장 → 보유) 지우며 호출자의 트랜잭션 안에서 실행해야 한다. 슬롯 확장 구매(professional_license_slots)
     * 같은 구매 기록은 건드리지 않는다.
     */
    public Removed deleteAll(Connection connection, UUID playerId) throws SQLException {
        int equipped = delete(connection, "active_professional_licenses", playerId);
        int life = delete(connection, "life_license_progress", playerId);
        int professional = delete(connection, "professional_license_progress", playerId);
        int owned = delete(connection, "player_licenses", playerId);
        return new Removed(life, professional, equipped, owned);
    }

    private static int delete(Connection connection, String table, UUID playerId) throws SQLException {
        // 테이블 이름은 위 상수만 들어온다 (사용자 입력 아님)
        try (var statement = connection.prepareStatement("DELETE FROM " + table + " WHERE player_uuid = ?")) {
            statement.setString(1, playerId.toString());
            return statement.executeUpdate();
        }
    }

    public void grantIfMissing(Connection connection, UUID playerID, LicenseType type) throws SQLException {
        String sql = """
                INSERT INTO player_licenses (player_uuid, license_id)
                VALUES (?, ?)
                ON DUPLICATE KEY UPDATE license_id = player_licenses.license_id
                """;

        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, playerID.toString());
            statement.setString(2, type.getId());
            statement.executeUpdate();
        }
    }

    public boolean owns(Connection connection, UUID playerID, LicenseType type) throws SQLException {
        String sql = """
                SELECT 1 FROM player_licenses
                WHERE player_uuid = ? AND license_id = ?
                """;

        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, playerID.toString());
            statement.setString(2, type.getId());
            try (var rows =  statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    public boolean meetsLicenseRequirement(Connection connection, UUID playerId, LicenseType type) throws SQLException {
        return switch (type.getCategory()) {
            case LIFE -> owns(connection, playerId, type);
            case PROFESSIONAL -> isProfessionalLicenseActive(connection, playerId, type.getId());
        };
    }

    private boolean isProfessionalLicenseActive(Connection connection, UUID playerId, String licenseId) throws SQLException {
        String sql = """
            SELECT 1
            FROM active_professional_licenses
            WHERE player_uuid = ? AND license_id = ?
            """;

        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, playerId.toString());
            statement.setString(2, licenseId);

            try (var rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }
}
