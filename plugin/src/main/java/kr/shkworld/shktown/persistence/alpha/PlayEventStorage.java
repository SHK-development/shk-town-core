package kr.shkworld.shktown.persistence.alpha;

import kr.shkworld.shktown.core.alpha.PlayEvent;
import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/** 플레이 이벤트 (alpha-data.md ADATA-REQ-002). 추가만 하고 고치거나 지우지 않는다. commit/rollback은 호출자가 한다. */
public final class PlayEventStorage {
    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, List.of("/db/play_events.sql"));
    }

    public void insertAll(Connection connection, List<PlayEvent> events) throws SQLException {
        try (var statement = connection.prepareStatement("INSERT INTO play_events"
                + " (occurred_at, player_uuid, kind, detail, world, x, y, z) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
            for (var event : events) {
                statement.setLong(1, event.at());
                statement.setString(2, event.player().toString());
                statement.setString(3, event.kind());
                statement.setString(4, event.detail());
                statement.setString(5, event.world());
                statement.setInt(6, event.x());
                statement.setInt(7, event.y());
                statement.setInt(8, event.z());
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }
}
