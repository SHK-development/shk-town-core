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
 *
 * <p>심화로 바뀌면 같은 트랜잭션에서 "전달 대기"({@code cityhall_arrival_pending})를 남긴다. 심화 위치 이동·안내·훅 명령은 시민이
 * 접속해 있을 때 메인 스레드에서 하므로, 기록 직후 시민이 나가거나 서버가 꺼져도 다음 접속 때 전달할 수 있다. 전달하면 지운다.
 */
public final class ArrivalStorage {
    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, List.of("/db/cityhall_arrivals.sql", "/db/cityhall_arrival_pending.sql"));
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
            if (statement.executeUpdate() != 1) {
                return false;
            }
        } catch (SQLIntegrityConstraintViolationException duplicate) {
            return false; // 같은 플레이어의 동시 완료: 먼저 쓴 쪽만 남는다
        }
        if (arrival.stage() == Arrival.Stage.ADVANCED) {
            addPending(connection, arrival.player(), now);
        }
        return true;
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
            if (statement.executeUpdate() != 1) {
                return false;
            }
        }
        if (to == Arrival.Stage.ADVANCED) {
            addPending(connection, player, now);
        }
        return true;
    }

    /** 심화 전달이 아직 안 됐는가 (접속 때 확인). */
    public boolean pendingAdvanced(Connection connection, UUID player) throws SQLException {
        try (var statement = connection.prepareStatement(
                "SELECT 1 FROM cityhall_arrival_pending WHERE player_uuid = ? AND stage = 'ADVANCED'")) {
            statement.setString(1, player.toString());
            try (var rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    /** 심화를 전달했다. 이미 없으면 false. */
    public boolean clearPending(Connection connection, UUID player) throws SQLException {
        try (var statement = connection.prepareStatement("DELETE FROM cityhall_arrival_pending WHERE player_uuid = ?")) {
            statement.setString(1, player.toString());
            return statement.executeUpdate() == 1;
        }
    }

    /**
     * 남은 옛 대기(전입 표만 수동으로 지운 경우 등)가 있어도 PK 중복으로 심화 기록 전체가 롤백되지 않게 덮어쓴다.
     * 지우고 넣기(DELETE+INSERT)는 MySQL REPEATABLE READ에서 없는 키 DELETE가 간격 잠금을 잡아, 여러 시민이 한 틱에
     * 심화될 때 교착으로 롤백된다(QA L2 D1, 2026-12-18). 같은 시민끼리는 cityhall_arrivals 행 잠금으로 이미 직렬화된다.
     */
    private void addPending(Connection connection, UUID player, long now) throws SQLException {
        try (var statement = connection.prepareStatement("INSERT INTO cityhall_arrival_pending"
                + " (player_uuid, stage, created_at) VALUES (?, 'ADVANCED', ?)"
                + " ON DUPLICATE KEY UPDATE stage = VALUES(stage), created_at = VALUES(created_at)")) {
            statement.setString(1, player.toString());
            statement.setLong(2, now);
            statement.executeUpdate();
        }
    }
}
