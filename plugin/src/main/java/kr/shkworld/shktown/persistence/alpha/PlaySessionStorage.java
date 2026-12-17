package kr.shkworld.shktown.persistence.alpha;

import kr.shkworld.shktown.core.alpha.EndReason;
import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * 접속 세션 (alpha-data.md ADATA-REQ-001). 접속하면 열린 행(left_at이 NULL)을 만들고, 나가면 같은 플레이어의 열린 행을
 * 닫는다. 서버가 비정상 종료돼 남은 열린 행은 다음 기동 때 {@link #closeLeftovers}로 마지막 생존 시각에 닫는다.
 * commit/rollback은 호출자가 한다.
 */
public final class PlaySessionStorage {
    /** 세션이 끝난 위치 (블록 좌표). 위치를 모르면 null. */
    public record Spot(String world, int x, int y, int z) {}

    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, List.of("/db/player_sessions.sql"));
    }

    public void open(Connection connection, UUID player, long now, boolean firstJoin) throws SQLException {
        try (var statement = connection.prepareStatement("INSERT INTO player_sessions"
                + " (player_uuid, joined_at, last_seen_at, first_join) VALUES (?, ?, ?, ?)")) {
            statement.setString(1, player.toString());
            statement.setLong(2, now);
            statement.setLong(3, now);
            statement.setBoolean(4, firstJoin);
            statement.executeUpdate();
        }
    }

    /** 접속 중인 플레이어들의 마지막 생존 시각을 갱신한다. */
    public void heartbeat(Connection connection, Collection<UUID> online, long now) throws SQLException {
        try (var statement = connection.prepareStatement(
                "UPDATE player_sessions SET last_seen_at = ? WHERE player_uuid = ? AND left_at IS NULL")) {
            for (var player : online) {
                statement.setLong(1, now);
                statement.setString(2, player.toString());
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    /** 플레이어의 열린 세션을 닫는다. 열린 행이 없으면 아무것도 하지 않는다(false). */
    public boolean close(Connection connection, UUID player, long now, EndReason reason, Spot spot)
            throws SQLException {
        try (var statement = connection.prepareStatement("UPDATE player_sessions SET left_at = ?, last_seen_at = ?,"
                + " end_reason = ?, world = ?, x = ?, y = ?, z = ? WHERE player_uuid = ? AND left_at IS NULL")) {
            statement.setLong(1, now);
            statement.setLong(2, now);
            statement.setString(3, reason.code());
            statement.setString(4, spot == null ? null : spot.world());
            statement.setObject(5, spot == null ? null : spot.x());
            statement.setObject(6, spot == null ? null : spot.y());
            statement.setObject(7, spot == null ? null : spot.z());
            statement.setString(8, player.toString());
            return statement.executeUpdate() > 0;
        }
    }

    /** 열린 세션 전부를 {@code now}에 닫는다 (플러그인 종료). 닫은 행 수. */
    public int closeAll(Connection connection, long now, EndReason reason) throws SQLException {
        try (var statement = connection.prepareStatement("UPDATE player_sessions SET left_at = ?, last_seen_at = ?,"
                + " end_reason = ? WHERE left_at IS NULL")) {
            statement.setLong(1, now);
            statement.setLong(2, now);
            statement.setString(3, reason.code());
            return statement.executeUpdate();
        }
    }

    /** 기동 때 남은 열린 세션을 마지막 생존 시각에 닫는다 (비정상 종료). 닫은 행 수. */
    public int closeLeftovers(Connection connection, EndReason reason) throws SQLException {
        try (var statement = connection.prepareStatement(
                "UPDATE player_sessions SET left_at = last_seen_at, end_reason = ? WHERE left_at IS NULL")) {
            statement.setString(1, reason.code());
            return statement.executeUpdate();
        }
    }
}
