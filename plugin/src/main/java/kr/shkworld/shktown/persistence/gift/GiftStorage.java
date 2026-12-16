package kr.shkworld.shktown.persistence.gift;

import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 선물함 (관리자 이벤트성 지급 전용). 지급 대상은 전체(ALL) 또는 특정 플레이어(TARGET, 오프라인 포함)다.
 * 전체 선물은 등록 시각 이전에 처음 접속한 플레이어만 받는다 (새 계정으로 이벤트 선물을 받는 어뷰징 방지).
 * 수령 기록의 기본키 (gift_id, player_uuid)가 중복 수령을 막는다: 같은 선물을 두 번 요청하면 한 번만 성공한다.
 * 수령 기록은 아이템 지급보다 먼저 남기므로 지급 전에 종료되면 아이템이 빠지는 쪽(중복 지급은 없음)이다.
 */
public final class GiftStorage {
    public record Gift(long id, String kind, String targetUuid, String itemId, int amount, String memo, String createdBy,
                       long createdAt, Long expiresAt) {}

    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, List.of("/db/gift_boxes.sql", "/db/gift_claims.sql"));
    }

    /** @param target null이면 전체 지급 */
    public long create(Connection connection, UUID target, String itemId, int amount, String memo, String createdBy,
                       long now, Long expiresAt) throws SQLException {
        try (var statement = connection.prepareStatement("""
                INSERT INTO gift_boxes (kind, target_uuid, item_id, amount, memo, created_by, created_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, Statement.RETURN_GENERATED_KEYS)) {
            statement.setString(1, target == null ? "ALL" : "TARGET");
            statement.setString(2, target == null ? null : target.toString());
            statement.setString(3, itemId);
            statement.setInt(4, amount);
            statement.setString(5, memo);
            statement.setString(6, createdBy);
            statement.setLong(7, now);
            if (expiresAt == null) {
                statement.setNull(8, java.sql.Types.BIGINT);
            } else {
                statement.setLong(8, expiresAt);
            }
            statement.executeUpdate();
            try (var keys = statement.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    /** 아직 받지 않았고 만료되지 않은, 이 플레이어가 받을 수 있는 선물 (오래된 순). */
    public List<Gift> claimable(Connection connection, UUID player, long now, long firstSeen) throws SQLException {
        try (var statement = connection.prepareStatement("""
                SELECT g.gift_id, g.kind, g.target_uuid, g.item_id, g.amount, g.memo, g.created_by, g.created_at, g.expires_at
                FROM gift_boxes g
                WHERE ((g.kind = 'ALL' AND g.created_at >= ?) OR g.target_uuid = ?)
                  AND (g.expires_at IS NULL OR g.expires_at > ?)
                  AND NOT EXISTS (SELECT 1 FROM gift_claims c WHERE c.gift_id = g.gift_id AND c.player_uuid = ?)
                ORDER BY g.gift_id
                """)) {
            statement.setLong(1, firstSeen);
            statement.setString(2, player.toString());
            statement.setLong(3, now);
            statement.setString(4, player.toString());
            return read(statement);
        }
    }

    public Optional<Gift> find(Connection connection, long giftId) throws SQLException {
        try (var statement = connection.prepareStatement("""
                SELECT gift_id, kind, target_uuid, item_id, amount, memo, created_by, created_at, expires_at
                FROM gift_boxes WHERE gift_id = ?
                """)) {
            statement.setLong(1, giftId);
            return read(statement).stream().findFirst();
        }
    }

    /**
     * 수령을 기록한다. 선물이 있고, 이 플레이어 대상이며, 만료 전일 때만 한 번 성공한다.
     * 이미 받았거나 받을 수 없으면 false (아이템을 주면 안 된다).
     */
    /**
     * 여러 선물을 한 트랜잭션으로 수령 기록한다 (모두 받기, 코드 리뷰 R0-①). 중간에 DB 오류가 나면 전부 되돌리고 예외를 던진다:
     * 기록만 남고 아이템은 못 받은 선물이 생기지 않는다. 이미 받았거나 받을 수 없는 선물은 건너뛴다.
     *
     * @return 이번에 기록한 선물 ID
     */
    public List<Long> claimAll(Connection connection, List<Long> giftIds, UUID player, long now, long firstSeen)
            throws SQLException {
        return kr.shkworld.shktown.persistence.JdbcTransaction.run(connection, c -> {
            var claimed = new ArrayList<Long>();
            for (long id : giftIds) {
                if (claim(c, id, player, now, firstSeen)) {
                    claimed.add(id);
                }
            }
            return claimed;
        });
    }

    public boolean claim(Connection connection, long giftId, UUID player, long now, long firstSeen)
            throws SQLException {
        try (var statement = connection.prepareStatement("""
                INSERT INTO gift_claims (gift_id, player_uuid, claimed_at)
                SELECT gift_id, ?, ? FROM gift_boxes
                WHERE gift_id = ? AND ((kind = 'ALL' AND created_at >= ?) OR target_uuid = ?)
                  AND (expires_at IS NULL OR expires_at > ?)
                """)) {
            statement.setString(1, player.toString());
            statement.setLong(2, now);
            statement.setLong(3, giftId);
            statement.setLong(4, firstSeen);
            statement.setString(5, player.toString());
            statement.setLong(6, now);
            return statement.executeUpdate() == 1;
        } catch (SQLException e) {
            if (e.getSQLState() != null && e.getSQLState().startsWith("23")) {
                return false; // 기본키 충돌 = 이미 받음
            }
            throw e;
        }
    }

    /** 수령 기록을 되돌린다: 기록 직후 아이템을 줄 수 없음이 확정된 경우에만 (예: 접속 종료). */
    public void unclaim(Connection connection, long giftId, UUID player) throws SQLException {
        try (var statement = connection.prepareStatement(
                "DELETE FROM gift_claims WHERE gift_id = ? AND player_uuid = ?")) {
            statement.setLong(1, giftId);
            statement.setString(2, player.toString());
            statement.executeUpdate();
        }
    }

    public int claimCount(Connection connection, long giftId) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT COUNT(*) FROM gift_claims WHERE gift_id = ?")) {
            statement.setLong(1, giftId);
            try (var rows = statement.executeQuery()) {
                rows.next();
                return rows.getInt(1);
            }
        }
    }

    /** 최근 선물 (관리자 조회용). */
    public List<Gift> recent(Connection connection, int limit) throws SQLException {
        try (var statement = connection.prepareStatement("""
                SELECT gift_id, kind, target_uuid, item_id, amount, memo, created_by, created_at, expires_at
                FROM gift_boxes ORDER BY gift_id DESC LIMIT ?
                """)) {
            statement.setInt(1, limit);
            return read(statement);
        }
    }

    private static List<Gift> read(java.sql.PreparedStatement statement) throws SQLException {
        var gifts = new ArrayList<Gift>();
        try (var rows = statement.executeQuery()) {
            while (rows.next()) {
                long expires = rows.getLong(9);
                gifts.add(new Gift(rows.getLong(1), rows.getString(2), rows.getString(3), rows.getString(4),
                        rows.getInt(5), rows.getString(6), rows.getString(7), rows.getLong(8),
                        rows.wasNull() ? null : expires));
            }
        }
        return gifts;
    }
}
