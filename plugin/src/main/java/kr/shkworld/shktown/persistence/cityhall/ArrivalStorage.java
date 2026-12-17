package kr.shkworld.shktown.persistence.cityhall;

import kr.shkworld.shktown.core.cityhall.Arrival;
import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 신규 시민 전입 상태 (cityhall.md CITYHALL-REQ-003). 플레이어당 한 행이고, 대기에서 끝 상태로는 한 번만 바뀐다(조건부 UPDATE).
 * commit/rollback은 호출자가 한다.
 */
public final class ArrivalStorage {
    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, List.of("/db/cityhall_arrivals.sql"));
    }

    public Optional<Arrival> find(Connection connection, UUID player) throws SQLException {
        try (var statement = connection.prepareStatement(
                "SELECT stage, started_at FROM cityhall_arrivals WHERE player_uuid = ?")) {
            statement.setString(1, player.toString());
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return Optional.empty();
                }
                return Optional.of(new Arrival(player, Arrival.Stage.valueOf(rows.getString(1)), rows.getLong(2)));
            }
        }
    }

    /** 처음 튜토리얼을 마쳤을 때만 기록한다. 이미 있으면(다시 완료) false. */
    public boolean insert(Connection connection, Arrival arrival, long now) throws SQLException {
        if (find(connection, arrival.player()).isPresent()) {
            return false;
        }
        try (var statement = connection.prepareStatement("INSERT INTO cityhall_arrivals"
                + " (player_uuid, stage, started_at, updated_at, guided_by) VALUES (?, ?, ?, ?, NULL)")) {
            statement.setString(1, arrival.player().toString());
            statement.setString(2, arrival.stage().name());
            statement.setLong(3, arrival.startedAt());
            statement.setLong(4, now);
            return statement.executeUpdate() == 1;
        } catch (SQLIntegrityConstraintViolationException duplicate) {
            return false; // 같은 플레이어의 동시 완료: 먼저 쓴 쪽만 남는다
        }
    }

    /** 대기 중일 때만 끝 상태로 바꾼다. 이미 끝났으면 false (안내와 심화가 겹쳐도 한 번만). */
    public boolean finish(Connection connection, UUID player, Arrival.Stage to, UUID guidedBy, long now)
            throws SQLException {
        if (!to.done()) {
            throw new IllegalArgumentException("끝 상태로만 바꿉니다: " + to);
        }
        try (var statement = connection.prepareStatement("UPDATE cityhall_arrivals SET stage = ?, updated_at = ?,"
                + " guided_by = ? WHERE player_uuid = ? AND stage = 'WAITING'")) {
            statement.setString(1, to.name());
            statement.setLong(2, now);
            statement.setString(3, guidedBy == null ? null : guidedBy.toString());
            statement.setString(4, player.toString());
            return statement.executeUpdate() == 1;
        }
    }
}
