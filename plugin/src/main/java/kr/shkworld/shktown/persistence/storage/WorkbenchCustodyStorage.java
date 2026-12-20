package kr.shkworld.shktown.persistence.storage;

import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 요리 조리대에 올려놓은 투입물 기록 (COOK-REQ-010~012). 화면·조리대에 올린 재료와 아직 가져가지 않은 결과물은 플레이어
 * 인벤토리에 없으므로, 서버가 비정상 종료해도 다음 접속 때 돌려줄 수 있게 남긴다. 플레이어당 한 행이며 내용이 비면
 * {@code contents}를 NULL로 둔다. 저장은 {@code revision}이 더 큰 것만 반영한다 (비동기 저장 순서가 바뀌어도 옛 내용이
 * 새 내용을 덮지 않는다, 추가 인벤토리와 같은 규칙).
 */
public final class WorkbenchCustodyStorage {
    /** @param contents 직렬화한 아이템 */
    public record Saved(String stationId, byte[] contents, long revision) {}

    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, List.of("/db/workbench_custody.sql"));
    }

    /** 돌려줄 투입물 (없으면 비어 있다). */
    public Optional<Saved> find(Connection c, UUID player) throws SQLException {
        try (var statement = c.prepareStatement(
                "SELECT station_id, contents, revision FROM workbench_custody WHERE player_uuid = ? AND contents IS NOT NULL")) {
            statement.setString(1, player.toString());
            try (var rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(new Saved(rows.getString(1), rows.getBytes(2), rows.getLong(3)))
                        : Optional.empty();
            }
        }
    }

    /**
     * 투입물을 기록한다. 더 새 기록이 이미 있으면 바꾸지 않는다.
     *
     * @param contents 직렬화한 아이템, 비었으면 null
     * @return 반영했으면 true
     */
    public boolean save(Connection c, UUID player, String stationId, byte[] contents, long revision) throws SQLException {
        try (var statement = c.prepareStatement(
                "INSERT IGNORE INTO workbench_custody (player_uuid, station_id, contents, revision) VALUES (?, ?, NULL, ?)")) {
            statement.setString(1, player.toString());
            statement.setString(2, stationId);
            statement.setLong(3, Long.MIN_VALUE);
            statement.executeUpdate();
        }
        try (var statement = c.prepareStatement(
                "UPDATE workbench_custody SET station_id = ?, contents = ?, revision = ?, updated_at = CURRENT_TIMESTAMP WHERE player_uuid = ? AND revision < ?")) {
            statement.setString(1, stationId);
            statement.setBytes(2, contents);
            statement.setLong(3, revision);
            statement.setString(4, player.toString());
            statement.setLong(5, revision);
            return statement.executeUpdate() == 1;
        }
    }

    /**
     * 돌려주기 전에 기록을 비운다. 읽은 뒤 바뀌지 않은 기록만 비워, 한 기록을 두 번 돌려주지 않는다.
     *
     * @return 비웠으면 true (이 호출자만 돌려준다)
     */
    public boolean claim(Connection c, UUID player, long revision) throws SQLException {
        try (var statement = c.prepareStatement(
                "UPDATE workbench_custody SET contents = NULL WHERE player_uuid = ? AND revision = ? AND contents IS NOT NULL")) {
            statement.setString(1, player.toString());
            statement.setLong(2, revision);
            return statement.executeUpdate() == 1;
        }
    }
}
