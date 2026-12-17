package kr.shkworld.shktown.persistence.living;

import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;

/**
 * 생활 도감 기록 (core/life-dex.md): 콘텐츠마다 시도 횟수, 성공 수, 아이템 ID별 획득 수를 쌓는다. 보상과 도감 항목 목록은 여기 없다.
 *
 * <p>낚시는 이미 배포된 {@code fishing_stats}·{@code fishing_catches}에 계속 쓴다({@link FishingRecords}). 이관하지 않는
 * 이유: 운영 데이터를 옮기다 실패하거나 이중 기록되는 위험이 이득(저장소 통일)보다 크다. 호출하는 쪽은 콘텐츠를 인자로
 * 주기만 하면 되고 어느 표에 쓰는지는 여기서만 안다. 나머지 콘텐츠는 {@code dex_stats}·{@code dex_catches}를 쓴다.
 *
 * <p>트랜잭션은 호출하는 쪽이 정한다 (저장소는 commit/rollback을 하지 않는다). 메인 스레드에서 호출하지 않는다.
 */
public final class LifeRecords {
    /** 한 콘텐츠의 한 플레이어 기록. 기록이 없으면 0과 빈 맵. */
    public record Stats(long attempts, long successes, Map<String, Long> catches) {
        public static final Stats EMPTY = new Stats(0, 0, Map.of());

        public Stats {
            catches = Map.copyOf(catches);
        }
    }

    static final List<String> DEX_SCHEMA = List.of("/db/dex_stats.sql", "/db/dex_catches.sql");

    private final FishingRecords fishing = new FishingRecords();
    private final List<String> dexSchema;
    private volatile boolean fishingTables;
    private volatile boolean dexTables;

    public LifeRecords() {
        this(DEX_SCHEMA);
    }

    LifeRecords(List<String> dexSchema) {
        this.dexSchema = List.copyOf(dexSchema);
    }

    /**
     * 표를 만든다 (이미 있으면 그대로). 이미 배포된 낚시 표를 먼저 만들어, 도감 표를 만들지 못해도 낚시 기록은 계속된다
     * ({@link #fishingReady()}). 도감 표가 없으면 낚시 외 콘텐츠의 기록은 건너뛰고 조회는 빈 기록이다.
     */
    public void initialize(DataSource source) throws IOException, SQLException {
        fishing.initialize(source);
        fishingTables = true;
        SqlSchema.run(source, dexSchema);
        dexTables = true;
    }

    /** 낚시 표가 준비됐다 ({@link #initialize}가 도감 표에서 실패했어도 낚시는 쓸 수 있다). */
    public boolean fishingReady() {
        return fishingTables;
    }

    /** 시도 1회를 더한다. {@code success}면 성공 수도 1 더한다. */
    public void attempt(Connection c, UUID player, DexContent content, boolean success) throws SQLException {
        Objects.requireNonNull(content, "content");
        if (content == DexContent.FISHING) {
            fishing.attempt(c, player, success);
            return;
        }
        if (!dexTables) {
            return;
        }
        try (var statement = c.prepareStatement("""
                INSERT INTO dex_stats (player_uuid, content, attempts, successes) VALUES (?, ?, 1, ?)
                ON DUPLICATE KEY UPDATE attempts = dex_stats.attempts + 1,
                                        successes = dex_stats.successes + ?""")) {
            int added = success ? 1 : 0;
            statement.setString(1, player.toString());
            statement.setString(2, content.key());
            statement.setInt(3, added);
            statement.setInt(4, added);
            statement.executeUpdate();
        }
    }

    /** 얻은 아이템 수를 더한다. 수량이 0 이하인 항목은 건너뛴다. 비어 있으면 아무것도 하지 않는다. */
    public void caught(Connection c, UUID player, DexContent content, Map<String, Integer> items) throws SQLException {
        Objects.requireNonNull(content, "content");
        var positive = new TreeMap<String, Integer>();
        items.forEach((id, amount) -> {
            if (amount != null && amount > 0) {
                positive.put(id, amount);
            }
        });
        if (positive.isEmpty()) {
            return;
        }
        if (content == DexContent.FISHING) {
            fishing.caught(c, player, positive);
            return;
        }
        if (!dexTables) {
            return;
        }
        try (var statement = c.prepareStatement("""
                INSERT INTO dex_catches (player_uuid, content, item_id, amount) VALUES (?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE amount = dex_catches.amount + ?""")) {
            for (var item : positive.entrySet()) {
                statement.setString(1, player.toString());
                statement.setString(2, content.key());
                statement.setString(3, item.getKey());
                statement.setLong(4, item.getValue());
                statement.setLong(5, item.getValue());
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    public Stats stats(Connection c, UUID player, DexContent content) throws SQLException {
        Objects.requireNonNull(content, "content");
        if (content == DexContent.FISHING) {
            var legacy = fishing.stats(c, player);
            return new Stats(legacy.attempts(), legacy.successes(), legacy.catches());
        }
        if (!dexTables) {
            return Stats.EMPTY;
        }
        long attempts = 0;
        long successes = 0;
        try (var statement = c.prepareStatement(
                "SELECT attempts, successes FROM dex_stats WHERE player_uuid = ? AND content = ?")) {
            statement.setString(1, player.toString());
            statement.setString(2, content.key());
            try (var rows = statement.executeQuery()) {
                if (rows.next()) {
                    attempts = rows.getLong(1);
                    successes = rows.getLong(2);
                }
            }
        }
        var catches = new TreeMap<String, Long>();
        try (var statement = c.prepareStatement(
                "SELECT item_id, amount FROM dex_catches WHERE player_uuid = ? AND content = ?")) {
            statement.setString(1, player.toString());
            statement.setString(2, content.key());
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    catches.put(rows.getString(1), rows.getLong(2));
                }
            }
        }
        return new Stats(attempts, successes, catches);
    }
}
