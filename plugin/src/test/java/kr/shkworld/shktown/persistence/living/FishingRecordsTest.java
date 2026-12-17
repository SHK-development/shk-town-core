package kr.shkworld.shktown.persistence.living;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FishingRecordsTest {
    @Test
    void attemptsSuccessesAndCatchesAccumulatePerPlayer() throws Exception {
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        var records = new FishingRecords();
        records.initialize(db);
        var me = UUID.randomUUID();
        var other = UUID.randomUUID();
        try (var c = db.getConnection()) {
            assertEquals(new FishingRecords.Stats(0, 0, Map.of()), records.stats(c, me));

            records.attempt(c, me, false);
            records.attempt(c, me, true);
            records.attempt(c, me, true);
            records.caught(c, me, Map.of("shktown:carp", 2, "shktown:trash_can", 1));
            records.caught(c, me, Map.of("shktown:carp", 1));
            records.attempt(c, other, true);

            assertEquals(new FishingRecords.Stats(3, 2, Map.of("shktown:carp", 3L, "shktown:trash_can", 1L)),
                    records.stats(c, me));
            assertEquals(new FishingRecords.Stats(1, 1, Map.of()), records.stats(c, other));
        }
    }
}
