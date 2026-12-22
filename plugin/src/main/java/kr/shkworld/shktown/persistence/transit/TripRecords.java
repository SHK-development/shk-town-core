package kr.shkworld.shktown.persistence.transit;

import kr.shkworld.shktown.core.transit.TripRecord;
import kr.shkworld.shktown.core.transit.TripRecord.Kind;
import kr.shkworld.shktown.core.transit.TripRecord.State;
import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * 교통 이용 기록 표 {@code transit_trips} (TRANSIT-REQ-097). 끝난 기록은 다시 바꾸지 않는다: 상태를 바꾸는 문장은 모두 아직 열린
 * 기록만 고치므로 취소와 도착이 겹쳐도 먼저 온 결과 하나만 남는다.
 */
public final class TripRecords {
    private static final String COLUMNS = "trip_id, kind, player_uuid, player_name, route, from_id, to_id, cell, distance, "
            + "tickets, fare, refunded, treasury, state, reason, requested_at, boarded_at, ended_at";
    private static final String OPEN = "state IN ('REQUESTED', 'BOARDED')";

    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, List.of("/db/transit_trips.sql"));
    }

    public void insert(Connection c, TripRecord trip) throws SQLException {
        try (var statement = c.prepareStatement("INSERT INTO transit_trips (" + COLUMNS
                + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            statement.setString(1, trip.id().toString());
            statement.setString(2, trip.kind().name());
            statement.setString(3, trip.playerId().toString());
            statement.setString(4, trip.playerName());
            statement.setString(5, trip.route());
            statement.setString(6, trip.fromId());
            statement.setString(7, trip.toId());
            statement.setString(8, trip.cell());
            statement.setInt(9, trip.distance());
            statement.setInt(10, trip.tickets());
            statement.setLong(11, trip.fare());
            statement.setLong(12, trip.refunded());
            statement.setLong(13, trip.treasury());
            statement.setString(14, trip.state().name());
            statement.setString(15, trip.reason());
            statement.setLong(16, trip.requestedAt());
            set(statement, 17, trip.boardedAt());
            set(statement, 18, trip.endedAt());
            statement.executeUpdate();
        }
    }

    /** 내부 공간에 탔다. @return 기다리는 중이 아니었으면 false */
    public boolean boarded(Connection c, UUID id, long now) throws SQLException {
        try (var statement = c.prepareStatement(
                "UPDATE transit_trips SET state = 'BOARDED', boarded_at = ? WHERE trip_id = ? AND state = 'REQUESTED'")) {
            statement.setLong(1, now);
            statement.setString(2, id.toString());
            return statement.executeUpdate() == 1;
        }
    }

    /** 결과를 한 번만 확정한다. @return 이미 끝난 이용이면 false (아무것도 바꾸지 않는다) */
    public boolean close(Connection c, UUID id, State state, String reason, long refunded, long treasury, long now)
            throws SQLException {
        try (var statement = c.prepareStatement("UPDATE transit_trips SET state = ?, reason = ?, refunded = ?, treasury = ?, "
                + "ended_at = ? WHERE trip_id = ? AND " + OPEN)) {
            statement.setString(1, state.name());
            statement.setString(2, reason.length() <= 64 ? reason : reason.substring(0, 64));
            statement.setLong(3, refunded);
            statement.setLong(4, treasury);
            statement.setLong(5, now);
            statement.setString(6, id.toString());
            return statement.executeUpdate() == 1;
        }
    }

    /** 요금을 받지 못해 신청을 받지 않은 것으로 닫는다. */
    public void refuse(Connection c, UUID id, String reason, long now) throws SQLException {
        try (var statement = c.prepareStatement("UPDATE transit_trips SET state = 'REFUSED', reason = ?, fare = 0, ended_at = ? "
                + "WHERE trip_id = ? AND " + OPEN)) {
            statement.setString(1, reason);
            statement.setLong(2, now);
            statement.setString(3, id.toString());
            statement.executeUpdate();
        }
    }

    /** 실제로 내린 곳을 남긴다 (버스는 탈 때 내릴 곳을 모른다). */
    public void destination(Connection c, UUID id, String stationId) throws SQLException {
        try (var statement = c.prepareStatement("UPDATE transit_trips SET to_id = ? WHERE trip_id = ? AND " + OPEN)) {
            statement.setString(1, stationId);
            statement.setString(2, id.toString());
            statement.executeUpdate();
        }
    }

    public Optional<TripRecord> find(Connection c, UUID id) throws SQLException {
        try (var statement = c.prepareStatement("SELECT " + COLUMNS + " FROM transit_trips WHERE trip_id = ?")) {
            statement.setString(1, id.toString());
            return read(statement).stream().findFirst();
        }
    }

    /** 서버가 꺼질 때 열려 있던 이용. */
    public List<TripRecord> open(Connection c, Kind kind, long before) throws SQLException {
        try (var statement = c.prepareStatement("SELECT " + COLUMNS + " FROM transit_trips WHERE kind = ? AND " + OPEN
                + " AND requested_at < ?")) {
            statement.setString(1, kind.name());
            statement.setLong(2, before);
            return read(statement);
        }
    }

    /** 한 사람의 최근 이용 (새것부터). */
    public List<TripRecord> recent(Connection c, UUID player, int limit, int offset) throws SQLException {
        try (var statement = c.prepareStatement("SELECT " + COLUMNS
                + " FROM transit_trips WHERE player_uuid = ? ORDER BY requested_at DESC, trip_id LIMIT ? OFFSET ?")) {
            statement.setString(1, player.toString());
            statement.setInt(2, limit);
            statement.setInt(3, offset);
            return read(statement);
        }
    }

    /** 수단·결과·사유별 합계. */
    public record Total(Kind kind, State state, String reason, long count, long fare, long refunded, long treasury) {
    }

    public List<Total> totals(Connection c, long from, long until) throws SQLException {
        try (var statement = c.prepareStatement("SELECT kind, state, reason, COUNT(*), SUM(fare), SUM(refunded), SUM(treasury) "
                + "FROM transit_trips WHERE requested_at >= ? AND requested_at < ? GROUP BY kind, state, reason "
                + "ORDER BY kind, state, reason")) {
            statement.setLong(1, from);
            statement.setLong(2, until);
            try (var rows = statement.executeQuery()) {
                var totals = new ArrayList<Total>();
                while (rows.next()) {
                    totals.add(new Total(Kind.valueOf(rows.getString(1)), State.valueOf(rows.getString(2)), rows.getString(3),
                            rows.getLong(4), rows.getLong(5), rows.getLong(6), rows.getLong(7)));
                }
                return totals;
            }
        }
    }

    private static List<TripRecord> read(PreparedStatement statement) throws SQLException {
        try (var row = statement.executeQuery()) {
            var trips = new ArrayList<TripRecord>();
            while (row.next()) {
                trips.add(new TripRecord(UUID.fromString(row.getString(1)), Kind.valueOf(row.getString(2)),
                        UUID.fromString(row.getString(3)), row.getString(4), row.getString(5), row.getString(6), row.getString(7),
                        row.getString(8), row.getInt(9), row.getInt(10), row.getLong(11), row.getLong(12), row.getLong(13),
                        State.valueOf(row.getString(14)), row.getString(15), row.getLong(16), time(row, 17), time(row, 18)));
            }
            return trips;
        }
    }

    private static OptionalLong time(ResultSet row, int column) throws SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? OptionalLong.empty() : OptionalLong.of(value);
    }

    private static void set(PreparedStatement statement, int index, OptionalLong value) throws SQLException {
        if (value.isPresent()) {
            statement.setLong(index, value.getAsLong());
        } else {
            statement.setNull(index, Types.BIGINT);
        }
    }
}
