package kr.shkworld.shktown.persistence.premium;

import kr.shkworld.shktown.persistence.JdbcTransaction;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 프리미엄 기간 연장과 엔더창고 저장 순서 (premium.md PREMIUM-REQ-001·002). */
class PremiumStorageTest {
    private static final long DAY = Duration.ofDays(1).toMillis();
    private final PremiumStorage storage = new PremiumStorage();
    private final UUID player = UUID.randomUUID();
    private JdbcDataSource db;

    @BeforeEach
    void setUp() throws Exception {
        db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        storage.initialize(db);
    }

    private long extend(int days, long now) throws Exception {
        return JdbcTransaction.run(db, c -> storage.extend(c, player, Duration.ofDays(days), now));
    }

    @Test
    void extendStartsNowWhenExpiredAndAppendsWhenActive() throws Exception {
        try (var c = db.getConnection()) {
            assertTrue(storage.expiresAt(c, player).isEmpty());
        }
        assertEquals(1_000 + 30 * DAY, extend(30, 1_000));
        // 아직 프리미엄: 남은 기간 뒤에 더한다
        assertEquals(1_000 + 37 * DAY, extend(7, 2_000));
        // 만료 뒤: 지금부터
        long later = 1_000 + 40 * DAY;
        assertEquals(later + 30 * DAY, extend(30, later));
        try (var c = db.getConnection()) {
            assertEquals(later + 30 * DAY, storage.expiresAt(c, player).getAsLong());
        }
    }

    @Test
    void olderEnderSaveNeverOverwritesNewer() throws Exception {
        try (var c = db.getConnection()) {
            assertTrue(storage.ender(c, player).isEmpty());
            assertTrue(storage.saveEnder(c, player, new byte[]{1}, 2));
            assertFalse(storage.saveEnder(c, player, new byte[]{9}, 1));
            assertFalse(storage.saveEnder(c, player, new byte[]{9}, 2));
            assertTrue(storage.saveEnder(c, player, new byte[]{3}, 5));
            var saved = storage.ender(c, player).orElseThrow();
            assertArrayEquals(new byte[]{3}, saved.contents());
            assertEquals(5, saved.revision());
        }
    }
}
