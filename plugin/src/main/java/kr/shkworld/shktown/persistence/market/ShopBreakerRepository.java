package kr.shkworld.shktown.persistence.market;

import kr.shkworld.shktown.core.economy.EconomyTypes.ActorType;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 차단기 상태 1행과 감사 이벤트(append-only). 상태 변경은 모두 읽은 {@code version} 조건부 UPDATE이고
 * 이벤트의 {@code seq}는 변경 후 version과 같다. 트랜잭션 경계는 호출자({@code JdbcTransaction})가 가진다.
 */
public final class ShopBreakerRepository {
    public enum State { ALLOWED, BLOCKED }

    public record Row(State state, long version, String reason, Instant updatedAt) {}

    public record EventRow(long seq, String eventType, UUID tripId, ActorType actorType, UUID actorId,
                           String note, Instant occurredAt, Instant createdAt) {}

    private final String breakerId;

    public ShopBreakerRepository(String breakerId) {
        this.breakerId = breakerId;
    }

    /** 상태 행이 없으면 허용 상태(version 0)로 만든다. 동시에 만들어도 하나만 남는다. */
    public void ensureRow(Connection connection, Instant now) throws SQLException {
        if (find(connection).isPresent()) {
            return;
        }
        try (var statement = connection.prepareStatement(
                "INSERT INTO market_breaker (breaker_id, state, version, reason, updated_at) VALUES (?, 'ALLOWED', 0, NULL, ?)")) {
            statement.setString(1, breakerId);
            statement.setObject(2, utc(now));
            statement.executeUpdate();
        } catch (SQLException e) {
            if (e.getSQLState() == null || !e.getSQLState().startsWith("23") || find(connection).isEmpty()) {
                throw e;
            }
        }
    }

    public Optional<Row> find(Connection connection) throws SQLException {
        try (var statement = connection.prepareStatement(
                "SELECT state, version, reason, updated_at FROM market_breaker WHERE breaker_id = ?")) {
            statement.setString(1, breakerId);
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return Optional.empty();
                }
                return Optional.of(new Row(State.valueOf(rows.getString("state")), rows.getLong("version"),
                        rows.getString("reason"), instant(rows.getObject("updated_at", LocalDateTime.class))));
            }
        }
    }

    public boolean tripRecorded(Connection connection, UUID tripId) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT 1 FROM market_breaker_events WHERE trip_id = ?")) {
            statement.setString(1, tripId.toString());
            try (var rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    /**
     * {@code expectedVersion}일 때만 상태를 바꾸고 이벤트를 남긴다. 0행이면(그 사이 다른 변경) false이며 아무것도
     * 쓰지 않는다. 이벤트 INSERT가 실패하면 예외가 나고 호출자의 트랜잭션이 상태 변경까지 롤백한다.
     */
    public boolean change(Connection connection, long expectedVersion, State to, String reason, String eventType,
                          UUID tripId, ActorType actorType, UUID actorId, String note, Instant occurredAt,
                          Instant now) throws SQLException {
        long next = expectedVersion + 1;
        try (var statement = connection.prepareStatement(
                "UPDATE market_breaker SET state = ?, version = ?, reason = ?, updated_at = ?"
                        + " WHERE breaker_id = ? AND version = ?")) {
            statement.setString(1, to.name());
            statement.setLong(2, next);
            statement.setString(3, reason);
            statement.setObject(4, utc(now));
            statement.setString(5, breakerId);
            statement.setLong(6, expectedVersion);
            if (statement.executeUpdate() != 1) {
                return false;
            }
        }
        try (var statement = connection.prepareStatement(
                "INSERT INTO market_breaker_events (breaker_id, seq, event_type, trip_id, actor_type, actor_uuid, note,"
                        + " occurred_at, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            statement.setString(1, breakerId);
            statement.setLong(2, next);
            statement.setString(3, eventType);
            statement.setString(4, tripId == null ? null : tripId.toString());
            statement.setString(5, actorType.name());
            statement.setString(6, actorId == null ? null : actorId.toString());
            statement.setString(7, note);
            statement.setObject(8, utc(occurredAt));
            statement.setObject(9, utc(now));
            statement.executeUpdate();
        }
        return true;
    }

    /** 최근 이벤트, 최신순. */
    public List<EventRow> recentEvents(Connection connection, int limit) throws SQLException {
        try (var statement = connection.prepareStatement(
                "SELECT seq, event_type, trip_id, actor_type, actor_uuid, note, occurred_at, created_at"
                        + " FROM market_breaker_events WHERE breaker_id = ? ORDER BY seq DESC LIMIT ?")) {
            statement.setString(1, breakerId);
            statement.setInt(2, limit);
            try (var rows = statement.executeQuery()) {
                var events = new ArrayList<EventRow>();
                while (rows.next()) {
                    var trip = rows.getString("trip_id");
                    var actor = rows.getString("actor_uuid");
                    events.add(new EventRow(rows.getLong("seq"), rows.getString("event_type"),
                            trip == null ? null : UUID.fromString(trip), ActorType.valueOf(rows.getString("actor_type")),
                            actor == null ? null : UUID.fromString(actor), rows.getString("note"),
                            instant(rows.getObject("occurred_at", LocalDateTime.class)),
                            instant(rows.getObject("created_at", LocalDateTime.class))));
                }
                return events;
            }
        }
    }

    static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant.truncatedTo(ChronoUnit.MILLIS), ZoneOffset.UTC);
    }

    static Instant instant(LocalDateTime utc) {
        return utc.toInstant(ZoneOffset.UTC);
    }
}
