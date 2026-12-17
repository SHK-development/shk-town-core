package kr.shkworld.shktown.persistence.living;

import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * 낚시 도감 기록 (PM 지시 2026-12-17, 보상은 기획 미정): 낚시 횟수(결과가 나온 낚시), 미니게임 성공 수, 아이템별 획득 수.
 * 획득 수는 실제로 지급한 보상 아이템 기준이다 (물고기 외 추가 아이템 포함).
 */
public final class FishingRecords {
    public record Stats(long attempts, long successes, Map<String, Long> catches) {}

    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, List.of("/db/fishing_stats.sql", "/db/fishing_catches.sql"));
    }

    public void attempt(Connection c, UUID player, boolean success) throws SQLException {
        try (var statement = c.prepareStatement("""
                INSERT INTO fishing_stats (player_uuid, attempts, successes) VALUES (?, 1, ?)
                ON DUPLICATE KEY UPDATE attempts = fishing_stats.attempts + 1,
                                        successes = fishing_stats.successes + ?""")) {
            int added = success ? 1 : 0;
            statement.setString(1, player.toString());
            statement.setInt(2, added);
            statement.setInt(3, added);
            statement.executeUpdate();
        }
    }

    /** @param items 아이템 ID → 지급한 수 */
    public void caught(Connection c, UUID player, Map<String, Integer> items) throws SQLException {
        try (var statement = c.prepareStatement("""
                INSERT INTO fishing_catches (player_uuid, item_id, amount) VALUES (?, ?, ?)
                ON DUPLICATE KEY UPDATE amount = fishing_catches.amount + ?""")) {
            for (var item : items.entrySet()) {
                statement.setString(1, player.toString());
                statement.setString(2, item.getKey());
                statement.setLong(3, item.getValue());
                statement.setLong(4, item.getValue());
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    public Stats stats(Connection c, UUID player) throws SQLException {
        long attempts = 0;
        long successes = 0;
        try (var statement = c.prepareStatement(
                "SELECT attempts, successes FROM fishing_stats WHERE player_uuid = ?")) {
            statement.setString(1, player.toString());
            try (var rows = statement.executeQuery()) {
                if (rows.next()) {
                    attempts = rows.getLong(1);
                    successes = rows.getLong(2);
                }
            }
        }
        var catches = new TreeMap<String, Long>();
        try (var statement = c.prepareStatement(
                "SELECT item_id, amount FROM fishing_catches WHERE player_uuid = ?")) {
            statement.setString(1, player.toString());
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    catches.put(rows.getString(1), rows.getLong(2));
                }
            }
        }
        return new Stats(attempts, successes, catches);
    }
}
