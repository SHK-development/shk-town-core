package kr.shkworld.shktown.persistence.storage;

import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;

/**
 * 추가 인벤토리 (크레딧 기획서 §3.다): 열린 줄 수와 내용. 줄 수는 확장권을 쓸 때만 늘고 줄지 않는다(영구).
 * 내용 저장은 {@code revision}이 더 큰 것만 반영한다 (프리미엄 엔더창고와 같은 규칙).
 */
public final class ExtraInventoryStorage {
    /** 기획서 §3.다.c 라: 기본 인벤토리와 별개로 최대 6줄(54칸). */
    public static final int MAX_ROWS = 6;

    /** @param contents 직렬화한 아이템 (저장한 적 없으면 null) */
    public record Saved(byte[] contents, long revision) {}

    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, List.of("/db/extra_inventory.sql"));
    }

    /** 열린 줄 수 (기록이 없으면 0). */
    public int rows(Connection c, UUID player) throws SQLException {
        try (var statement = c.prepareStatement("SELECT rows_open FROM extra_inventory WHERE player_uuid = ?")) {
            statement.setString(1, player.toString());
            try (var rows = statement.executeQuery()) {
                return rows.next() ? rows.getInt(1) : 0;
            }
        }
    }

    public Optional<Saved> contents(Connection c, UUID player) throws SQLException {
        try (var statement = c.prepareStatement("SELECT contents, revision FROM extra_inventory WHERE player_uuid = ?")) {
            statement.setString(1, player.toString());
            try (var rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(new Saved(rows.getBytes(1), rows.getLong(2))) : Optional.empty();
            }
        }
    }

    /**
     * 줄을 늘린다. 합계가 {@link #MAX_ROWS}를 넘으면 아무것도 바꾸지 않는다 (§3.다.c 라: 넘으면 사용할 수 없다).
     * 판정과 증가가 한 UPDATE라 동시에 써도 한도를 넘지 않는다.
     *
     * @return 늘린 뒤 줄 수, 넘으면 비어 있다
     */
    public OptionalInt expand(Connection c, UUID player, int rows) throws SQLException {
        if (rows < 1 || rows > MAX_ROWS) {
            throw new IllegalArgumentException("확장 줄 수는 1~" + MAX_ROWS + "입니다: " + rows);
        }
        try (var statement = c.prepareStatement(
                "INSERT IGNORE INTO extra_inventory (player_uuid, rows_open, revision) VALUES (?, 0, 0)")) {
            statement.setString(1, player.toString());
            statement.executeUpdate();
        }
        try (var statement = c.prepareStatement(
                "UPDATE extra_inventory SET rows_open = rows_open + ? WHERE player_uuid = ? AND rows_open + ? <= ?")) {
            statement.setInt(1, rows);
            statement.setString(2, player.toString());
            statement.setInt(3, rows);
            statement.setInt(4, MAX_ROWS);
            if (statement.executeUpdate() != 1) {
                return OptionalInt.empty();
            }
        }
        return OptionalInt.of(rows(c, player));
    }

    /** 더 새 내용이 이미 저장돼 있으면 false. 행은 확장 때 만들어진다 (줄이 없으면 열 수 없다). */
    public boolean save(Connection c, UUID player, byte[] contents, long revision) throws SQLException {
        try (var statement = c.prepareStatement(
                "UPDATE extra_inventory SET contents = ?, revision = ? WHERE player_uuid = ? AND revision < ?")) {
            statement.setBytes(1, contents);
            statement.setLong(2, revision);
            statement.setString(3, player.toString());
            statement.setLong(4, revision);
            return statement.executeUpdate() == 1;
        }
    }
}
