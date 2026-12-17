package kr.shkworld.shktown.persistence.living;

import org.h2.jdbcx.JdbcDataSource;

import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class LifeRecordsH2Test extends LifeRecordsContract {
    @Override
    DataSource newDatabase() {
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        return db;
    }

    /** 도감 표를 못 만들어도 낚시 기록은 계속되고, 다른 콘텐츠는 기록 없이 빈 값이다 (QA L2 참고 a). */
    @Test
    void dexSchemaFailureKeepsFishingRecords() throws Exception {
        var source = newDatabase();
        var partial = new LifeRecords(List.of("/db/missing-dex-schema.sql"));
        assertThrows(IOException.class, () -> partial.initialize(source));
        assertTrue(partial.fishingReady());
        try (var c = source.getConnection()) {
            partial.attempt(c, me, DexContent.FISHING, true);
            partial.caught(c, me, DexContent.FISHING, Map.of("shktown:carp", 2));
            partial.attempt(c, me, DexContent.COOKING, true);
            partial.caught(c, me, DexContent.COOKING, Map.of("shktown:stew", 1));
            assertEquals(new LifeRecords.Stats(1, 1, Map.of("shktown:carp", 2L)), partial.stats(c, me, DexContent.FISHING));
            assertEquals(LifeRecords.Stats.EMPTY, partial.stats(c, me, DexContent.COOKING));
        }
    }
}
