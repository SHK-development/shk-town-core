package kr.shkworld.shktown.persistence.storage;

import kr.shkworld.shktown.core.storage.StoragePrices;
import kr.shkworld.shktown.core.storage.StorageSite;
import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 개인 창고 (장소·플레이어별). 행이 없으면 해금 전이다. 열 수는 한 번에 하나씩만 늘고 줄지 않는다.
 *
 * <p>내용 저장은 {@code revision}이 더 큰 것만 반영한다: 비동기 저장이 늦게 끝나도 이전 내용이 새 내용을 덮지 않는다.
 */
public final class StorageBoxStorage {
    /** @param contents 직렬화한 아이템 (아직 저장한 적 없으면 null) */
    public record Box(int rows, byte[] contents, long revision) {}

    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, List.of("/db/storage_boxes.sql"));
    }

    public Optional<Box> find(Connection c, UUID player, StorageSite site) throws SQLException {
        try (var statement = c.prepareStatement(
                "SELECT row_count, contents, revision FROM storage_boxes WHERE player_uuid = ? AND site_id = ?")) {
            statement.setString(1, player.toString());
            statement.setString(2, site.id());
            try (var rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(new Box(rows.getInt(1), rows.getBytes(2), rows.getLong(3)))
                        : Optional.empty();
            }
        }
    }

    /** 해금한 장소의 열 수 (운영진 조회). */
    public Map<StorageSite, Integer> rows(Connection c, UUID player) throws SQLException {
        var result = new EnumMap<StorageSite, Integer>(StorageSite.class);
        try (var statement = c.prepareStatement(
                "SELECT site_id, row_count FROM storage_boxes WHERE player_uuid = ?")) {
            statement.setString(1, player.toString());
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    var count = rows.getInt(2);
                    StorageSite.parse(rows.getString(1)).ifPresent(site -> result.put(site, count));
                }
            }
        }
        return result;
    }

    /**
     * 열 수가 {@code expected}일 때만 한 열 늘린다 (0이면 해금). 다르면 false이며 아무것도 바꾸지 않는다. 결제와 같은
     * 트랜잭션에서 부른다.
     */
    public boolean addRow(Connection c, UUID player, StorageSite site, int expected) throws SQLException {
        if (expected < 0 || expected >= StoragePrices.MAX_ROWS) {
            return false;
        }
        if (expected == 0) {
            try (var statement = c.prepareStatement(
                    "INSERT IGNORE INTO storage_boxes (player_uuid, site_id, row_count) VALUES (?, ?, 1)")) {
                statement.setString(1, player.toString());
                statement.setString(2, site.id());
                return statement.executeUpdate() == 1;
            }
        }
        try (var statement = c.prepareStatement("""
                UPDATE storage_boxes SET row_count = row_count + 1
                WHERE player_uuid = ? AND site_id = ? AND row_count = ?""")) {
            statement.setString(1, player.toString());
            statement.setString(2, site.id());
            statement.setInt(3, expected);
            return statement.executeUpdate() == 1;
        }
    }

    /** 더 새 내용이 이미 저장돼 있거나 해금 전이면 false. */
    public boolean save(Connection c, UUID player, StorageSite site, byte[] contents, long revision)
            throws SQLException {
        try (var statement = c.prepareStatement("""
                UPDATE storage_boxes SET contents = ?, revision = ?
                WHERE player_uuid = ? AND site_id = ? AND revision < ?""")) {
            statement.setBytes(1, contents);
            statement.setLong(2, revision);
            statement.setString(3, player.toString());
            statement.setString(4, site.id());
            statement.setLong(5, revision);
            return statement.executeUpdate() == 1;
        }
    }
}
