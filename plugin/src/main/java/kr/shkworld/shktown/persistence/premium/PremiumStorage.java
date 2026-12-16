package kr.shkworld.shktown.persistence.premium;

import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * 프리미엄 상태와 전용 엔더창고 (premium.md). 만료 시각은 epoch 밀리초다.
 *
 * <p>창고 내용 저장은 {@code revision}이 더 큰 것만 반영한다: 비동기 저장이 늦게 끝나도 이전 내용이 새 내용을 덮지 않는다
 * (개인 창고와 같은 규칙).
 */
public final class PremiumStorage {
    /** @param contents 직렬화한 아이템 (저장한 적 없으면 null) */
    public record Ender(byte[] contents, long revision) {}

    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, List.of("/db/premium_status.sql", "/db/premium_ender.sql"));
    }

    /** 한 번도 프리미엄이 아니었으면 비어 있다. */
    public OptionalLong expiresAt(Connection c, UUID player) throws SQLException {
        try (var statement = c.prepareStatement("SELECT expires_at FROM premium_status WHERE player_uuid = ?")) {
            statement.setString(1, player.toString());
            try (var rows = statement.executeQuery()) {
                return rows.next() ? OptionalLong.of(rows.getLong(1)) : OptionalLong.empty();
            }
        }
    }

    /**
     * 기간을 더한다: 아직 프리미엄이면 남은 기간 뒤에, 아니면 지금부터. 트랜잭션 안에서 부른다.
     *
     * @return 새 만료 시각
     */
    public long extend(Connection c, UUID player, Duration length, long now) throws SQLException {
        long expires = extended(lock(c, player), length, now);
        set(c, player, expires);
        return expires;
    }

    /**
     * 기간 합산 규칙: 아직 프리미엄이면 남은 기간 뒤에, 아니면 지금부터. 재구매 처리(PREMIUM-OPEN-002)가 정해지기 전까지
     * 이용권 구매도 이 규칙을 임시로 쓴다.
     */
    public static long extended(long current, Duration length, long now) {
        return Math.addExact(Math.max(now, current), length.toMillis());
    }

    /** 상태 행을 (없으면 만료 0으로 만들어) 배타 잠금하고 현재 만료 시각을 돌려준다. 트랜잭션 안에서 부른다. */
    public long lock(Connection c, UUID player) throws SQLException {
        try (var statement = c.prepareStatement(
                "INSERT IGNORE INTO premium_status (player_uuid, expires_at) VALUES (?, 0)")) {
            statement.setString(1, player.toString());
            statement.executeUpdate();
        }
        try (var statement = c.prepareStatement(
                "SELECT expires_at FROM premium_status WHERE player_uuid = ? FOR UPDATE")) {
            statement.setString(1, player.toString());
            try (var rows = statement.executeQuery()) {
                rows.next();
                return rows.getLong(1);
            }
        }
    }

    /** {@link #lock} 뒤에 부른다. */
    public void set(Connection c, UUID player, long expiresAt) throws SQLException {
        try (var statement = c.prepareStatement("UPDATE premium_status SET expires_at = ? WHERE player_uuid = ?")) {
            statement.setLong(1, expiresAt);
            statement.setString(2, player.toString());
            statement.executeUpdate();
        }
    }

    public Optional<Ender> ender(Connection c, UUID player) throws SQLException {
        try (var statement = c.prepareStatement(
                "SELECT contents, revision FROM premium_ender WHERE player_uuid = ?")) {
            statement.setString(1, player.toString());
            try (var rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(new Ender(rows.getBytes(1), rows.getLong(2))) : Optional.empty();
            }
        }
    }

    /** 더 새 내용이 이미 저장돼 있으면 false. */
    public boolean saveEnder(Connection c, UUID player, byte[] contents, long revision) throws SQLException {
        try (var statement = c.prepareStatement(
                "UPDATE premium_ender SET contents = ?, revision = ? WHERE player_uuid = ? AND revision < ?")) {
            statement.setBytes(1, contents);
            statement.setLong(2, revision);
            statement.setString(3, player.toString());
            statement.setLong(4, revision);
            if (statement.executeUpdate() == 1) {
                return true;
            }
        }
        try (var statement = c.prepareStatement(
                "INSERT IGNORE INTO premium_ender (player_uuid, contents, revision) VALUES (?, ?, ?)")) {
            statement.setString(1, player.toString());
            statement.setBytes(2, contents);
            statement.setLong(3, revision);
            return statement.executeUpdate() == 1;
        }
    }
}
