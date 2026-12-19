package kr.shkworld.shktown.persistence.alpha;

import kr.shkworld.shktown.core.alpha.ConfigVersion;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 설정 스냅샷 저장 (POL-110 D). H2(MySQL 모드)와 실제 MySQL에서 같은 동작을 확인한다. */
abstract class ConfigSnapshotStorageContract {
    abstract DataSource newDatabase() throws Exception;

    private DataSource db;
    private final ConfigSnapshotStorage storage = new ConfigSnapshotStorage();

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
        storage.initialize(db);
        storage.initialize(db);
    }

    private static ConfigVersion version(String content, Map<String, String> applied) {
        return ConfigVersion.of("time.yml", content.getBytes(StandardCharsets.UTF_8), applied);
    }

    private List<String> rows() throws Exception {
        var rows = new ArrayList<String>();
        try (var c = db.getConnection(); var s = c.createStatement(); var r = s.executeQuery(
                "SELECT taken_at, name, cause, sha256, applied, content FROM config_snapshots ORDER BY snapshot_id")) {
            while (r.next()) {
                rows.add(r.getLong(1) + "|" + r.getString(2) + "|" + r.getString(3) + "|" + r.getString(4) + "|"
                        + r.getString(5) + "|" + r.getString(6));
            }
        }
        return rows;
    }

    @Test
    void snapshotsAreAppendedInOrder() throws Exception {
        var first = version("scale:\n  farming: 1.0\n", Map.of("farming", "1.0"));
        var second = version("scale:\n  farming: 0.1\n", Map.of("farming", "0.1"));

        JdbcTransaction.run(db, c -> { storage.insert(c, 1_000, "boot", first); return null; });
        JdbcTransaction.run(db, c -> { storage.insert(c, 2_000, "reload", second); return null; });

        assertEquals(List.of(
                "1000|time.yml|boot|" + first.sha256() + "|farming=1.0|scale:\n  farming: 1.0\n",
                "2000|time.yml|reload|" + second.sha256() + "|farming=0.1|scale:\n  farming: 0.1\n"), rows());
    }

    @Test
    void koreanCommentsSurviveTheRoundTrip() throws Exception {
        var korean = version("# 시간 배율\nscale:\n  farming: 1.0\n", Map.of("farming", "1.0"));

        JdbcTransaction.run(db, c -> { storage.insert(c, 1, "boot", korean); return null; });

        assertEquals("# 시간 배율\nscale:\n  farming: 1.0\n", rows().getFirst().split("\\|", 6)[5]);
    }

    @Test
    void oversizedContentIsCutInsteadOfFailing() throws Exception {
        var big = version("a".repeat(ConfigVersion.MAX_CONTENT + 100), Map.of());

        JdbcTransaction.run(db, c -> { storage.insert(c, 1, "boot", big); return null; });

        assertEquals(ConfigVersion.MAX_CONTENT, rows().getFirst().split("\\|", 6)[5].length());
    }
}
