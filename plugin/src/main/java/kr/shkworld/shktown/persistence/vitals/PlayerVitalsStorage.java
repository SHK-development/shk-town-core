package kr.shkworld.shktown.persistence.vitals;

import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 플레이어 능력치 저장 (player_vitals, 능력치마다 한 행). 행이 없는 능력치는 처음이므로 호출자가 최대치로 시작한다.
 * 설정에서 뺀 능력치의 행은 지우지 않고 읽는 쪽이 무시한다.
 */
public final class PlayerVitalsStorage {
    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, List.of("/db/player_vitals.sql"));
    }

    /** 능력치 ID → 값. */
    public Map<String, Double> load(Connection connection, UUID player) throws SQLException {
        var values = new HashMap<String, Double>();
        try (var statement = connection.prepareStatement("SELECT vital, amount FROM player_vitals WHERE player_uuid = ?")) {
            statement.setString(1, player.toString());
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    values.put(rows.getString(1), rows.getDouble(2));
                }
            }
        }
        return values;
    }

    /** 주어진 능력치만 있으면 바꾸고 없으면 만든다. */
    public void save(Connection connection, UUID player, Map<String, Double> values, long now) throws SQLException {
        try (var statement = connection.prepareStatement("""
                INSERT INTO player_vitals (player_uuid, vital, amount, updated_at) VALUES (?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE amount = ?, updated_at = ?
                """)) {
            for (var entry : values.entrySet()) {
                statement.setString(1, player.toString());
                statement.setString(2, entry.getKey());
                statement.setDouble(3, entry.getValue());
                statement.setLong(4, now);
                statement.setDouble(5, entry.getValue());
                statement.setLong(6, now);
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }
}
