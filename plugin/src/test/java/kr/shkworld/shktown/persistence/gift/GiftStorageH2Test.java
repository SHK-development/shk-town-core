package kr.shkworld.shktown.persistence.gift;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** 선물함의 핵심 약속: 같은 선물은 한 사람이 한 번만 받고, 대상·만료를 지킨다. */
class GiftStorageH2Test {
    private static final long NOW = 1_000_000L;
    private final GiftStorage storage = new GiftStorage();
    private DataSource db;
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    @BeforeEach
    void setUp() throws Exception {
        var h2 = new JdbcDataSource();
        h2.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        db = h2;
        storage.initialize(db);
    }

    private long create(UUID target, Long expiresAt) throws Exception {
        try (var c = db.getConnection()) {
            return storage.create(c, target, "shktown:test_item", 3, "이벤트", "admin", NOW, expiresAt);
        }
    }

    private boolean claim(long id, UUID player, long now) throws Exception {
        try (var c = db.getConnection()) {
            return storage.claim(c, id, player, now);
        }
    }

    @Test
    void secondClaimOfSameGiftIsRejected() throws Exception {
        long id = create(null, null);

        assertTrue(claim(id, alice, NOW));
        assertFalse(claim(id, alice, NOW), "같은 선물을 두 번 받으면 안 된다");
        assertTrue(claim(id, bob, NOW), "다른 사람은 받을 수 있다 (전체 지급)");
    }

    @Test
    void concurrentClaimsGrantOnlyOnce() throws Exception {
        long id = create(null, null);
        var pool = Executors.newFixedThreadPool(8);
        var start = new CountDownLatch(1);
        var wins = new AtomicInteger();
        var futures = new java.util.ArrayList<java.util.concurrent.Future<?>>();
        for (int i = 0; i < 8; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                if (claim(id, alice, NOW)) {
                    wins.incrementAndGet();
                }
                return null;
            }));
        }
        start.countDown();
        for (var f : futures) {
            f.get();
        }
        pool.shutdown();

        assertEquals(1, wins.get(), "동시 요청에도 지급은 한 번");
    }

    @Test
    void targetedGiftCannotBeClaimedByOthers() throws Exception {
        long id = create(alice, null);

        assertFalse(claim(id, bob, NOW));
        assertTrue(claim(id, alice, NOW));
    }

    @Test
    void expiredGiftCannotBeClaimedOrListed() throws Exception {
        long id = create(null, NOW + 100);

        try (var c = db.getConnection()) {
            assertEquals(1, storage.claimable(c, alice, NOW).size());
            assertEquals(0, storage.claimable(c, alice, NOW + 100).size());
        }
        assertFalse(claim(id, alice, NOW + 100));
    }

    @Test
    void claimedGiftLeavesTheClaimableList() throws Exception {
        long id = create(null, null);
        long other = create(alice, null);

        claim(id, alice, NOW);

        try (var c = db.getConnection()) {
            var left = storage.claimable(c, alice, NOW);
            assertEquals(1, left.size());
            assertEquals(other, left.get(0).id());
            assertEquals(1, storage.claimable(c, bob, NOW).size(), "bob은 전체 지급 선물이 남아 있다");
            assertEquals(1, storage.claimCount(c, id));
        }
    }

    @Test
    void unclaimAllowsClaimingAgain() throws Exception {
        long id = create(null, null);
        claim(id, alice, NOW);

        try (var c = db.getConnection()) {
            storage.unclaim(c, id, alice);
        }

        assertTrue(claim(id, alice, NOW));
    }

    @Test
    void unknownGiftCannotBeClaimed() throws Exception {
        assertFalse(claim(999, alice, NOW));
    }
}
