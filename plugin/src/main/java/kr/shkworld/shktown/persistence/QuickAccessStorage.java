package kr.shkworld.shktown.persistence;

import kr.shkworld.shktown.core.common.QuickAccess;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 빠른 접근 목록 저장. 목록(scope)마다 즐겨찾기(F)·최근 사용(R)을 순서 번호로 보관하고, 저장은 목록 전체를 바꿔 쓴다.
 * commit/rollback은 호출자({@link JdbcTransaction})가 한다.
 */
public final class QuickAccessStorage {
    private static final String FAVORITE = "F";
    private static final String RECENT = "R";

    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, List.of("/db/quick_access.sql"));
    }

    public QuickAccess load(Connection connection, UUID player, String scope) throws SQLException {
        var favorites = new ArrayList<String>();
        var recent = new ArrayList<String>();
        try (var statement = connection.prepareStatement("SELECT kind, item_id FROM player_quick_access "
                + "WHERE player_uuid = ? AND scope = ? ORDER BY kind, position")) {
            statement.setString(1, player.toString());
            statement.setString(2, scope);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    (FAVORITE.equals(rows.getString(1)) ? favorites : recent).add(rows.getString(2));
                }
            }
        }
        return new QuickAccess(favorites, recent);
    }

    public void save(Connection connection, UUID player, String scope, QuickAccess access) throws SQLException {
        try (var delete = connection.prepareStatement(
                "DELETE FROM player_quick_access WHERE player_uuid = ? AND scope = ?")) {
            delete.setString(1, player.toString());
            delete.setString(2, scope);
            delete.executeUpdate();
        }
        insert(connection, player, scope, FAVORITE, access.favorites());
        insert(connection, player, scope, RECENT, access.recent());
    }

    private static void insert(Connection connection, UUID player, String scope, String kind, List<String> items)
            throws SQLException {
        if (items.isEmpty()) {
            return;
        }
        try (var statement = connection.prepareStatement(
                "INSERT INTO player_quick_access (player_uuid, scope, kind, position, item_id) VALUES (?, ?, ?, ?, ?)")) {
            for (int i = 0; i < items.size(); i++) {
                statement.setString(1, player.toString());
                statement.setString(2, scope);
                statement.setString(3, kind);
                statement.setInt(4, i);
                statement.setString(5, items.get(i));
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }
}
