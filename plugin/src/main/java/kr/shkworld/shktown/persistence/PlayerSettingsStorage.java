package kr.shkworld.shktown.persistence;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 플레이어 개인 설정 (키-값). 설정이 늘어도 테이블은 그대로이고 키 이름만 늘어난다. 행이 없으면 설정하지 않은 것이므로
 * 기본값은 사용하는 쪽이 정한다 (예: 미성숙 작물 보호는 기본 켜짐). 값은 문자열이며 해석은 호출자가 한다.
 */
public final class PlayerSettingsStorage {
    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, List.of("/db/player_settings.sql"));
    }

    public Optional<String> find(Connection connection, UUID player, String key) throws SQLException {
        try (var statement = connection.prepareStatement(
                "SELECT setting_value FROM player_settings WHERE player_uuid = ? AND setting_key = ?")) {
            statement.setString(1, player.toString());
            statement.setString(2, key);
            try (var rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(rows.getString(1)) : Optional.empty();
            }
        }
    }

    /** 있으면 바꾸고 없으면 만든다. 같은 키를 동시에 저장해도 한 행만 남는다 (기본키). */
    public void save(Connection connection, UUID player, String key, String value, long now) throws SQLException {
        try (var statement = connection.prepareStatement("""
                INSERT INTO player_settings (player_uuid, setting_key, setting_value, updated_at)
                VALUES (?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE setting_value = ?, updated_at = ?
                """)) {
            statement.setString(1, player.toString());
            statement.setString(2, key);
            statement.setString(3, value);
            statement.setLong(4, now);
            statement.setString(5, value);
            statement.setLong(6, now);
            statement.executeUpdate();
        }
    }
}
