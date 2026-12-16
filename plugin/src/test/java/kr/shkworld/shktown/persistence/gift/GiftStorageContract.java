package kr.shkworld.shktown.persistence.gift;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** 선물함의 핵심 약속: 같은 선물은 한 사람이 한 번만 받고, 대상·만료를 지킨다. */
abstract class GiftStorageContract {
    abstract DataSource newDatabase() throws Exception;

    private static final long NOW = 1_000_000L;
    /** 선물 등록(NOW)보다 먼저 접속한 기존 플레이어의 첫 접속 시각. */
    private static final long OLD_PLAYER = 500_000L;
    private final GiftStorage storage = new GiftStorage();
    private DataSource db;
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
        storage.initialize(db);
    }

    private long create(UUID target, Long expiresAt) throws Exception {
        try (var c = db.getConnection()) {
            return storage.create(c, target, "shktown:test_item", 3, "이벤트", "admin", NOW, expiresAt);
        }
    }

    private boolean claim(long id, UUID player, long now) throws Exception {
        try (var c = db.getConnection()) {
            return storage.claim(c, id, player, now, OLD_PLAYER);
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
            assertEquals(1, storage.claimable(c, alice, NOW, OLD_PLAYER).size());
            assertEquals(0, storage.claimable(c, alice, NOW + 100, OLD_PLAYER).size());
        }
        assertFalse(claim(id, alice, NOW + 100));
    }

    @Test
    void claimedGiftLeavesTheClaimableList() throws Exception {
        long id = create(null, null);
        long other = create(alice, null);

        claim(id, alice, NOW);

        try (var c = db.getConnection()) {
            var left = storage.claimable(c, alice, NOW, OLD_PLAYER);
            assertEquals(1, left.size());
            assertEquals(other, left.get(0).id());
            assertEquals(1, storage.claimable(c, bob, NOW, OLD_PLAYER).size(), "bob은 전체 지급 선물이 남아 있다");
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
    void playerWhoJoinedAfterGiftCreationCannotSeeOrClaimAllGift() throws Exception {
        long id = create(null, null);
        long newcomer = NOW + 1;

        try (var c = db.getConnection()) {
            assertEquals(0, storage.claimable(c, bob, NOW + 10, newcomer).size());
            assertFalse(storage.claim(c, id, bob, NOW + 10, newcomer), "등록 이후 첫 접속한 계정은 받을 수 없다");
            assertEquals(1, storage.claimable(c, alice, NOW + 10, OLD_PLAYER).size());
        }
    }

    @Test
    void targetedGiftIgnoresFirstJoinTime() throws Exception {
        long id = create(bob, null);

        try (var c = db.getConnection()) {
            assertTrue(storage.claim(c, id, bob, NOW + 10, NOW + 1), "지정 지급은 첫 접속 시각과 무관");
        }
    }

    /** N번째 수령 기록(INSERT INTO gift_claims)에서 DB 오류를 내는 연결 (QA G-1). */
    private static java.sql.Connection failingAt(java.sql.Connection real, int nth) {
        var inserts = new AtomicInteger();
        return (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(GiftStorageContract.class.getClassLoader(),
                new Class<?>[]{java.sql.Connection.class}, (proxy, method, args) -> {
                    if (method.getName().equals("prepareStatement") && args[0] instanceof String sql
                            && sql.contains("gift_claims") && sql.contains("INSERT") && inserts.incrementAndGet() == nth) {
                        throw new java.sql.SQLException("주입된 오류");
                    }
                    try {
                        return method.invoke(real, args);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    @Test
    void claimAllRollsBackEverythingOnADatabaseError() throws Exception {
        var ids = java.util.List.of(create(null, null), create(null, null), create(alice, null));
        try (var c = db.getConnection()) {
            assertThrows(java.sql.SQLException.class, () -> storage.claimAll(failingAt(c, 3), ids, alice, NOW, OLD_PLAYER));
        }
        try (var c = db.getConnection()) {
            for (long id : ids) {
                assertEquals(0, storage.claimCount(c, id), "앞의 두 건도 기록이 남지 않는다 (전부 롤백)");
            }
            assertEquals(3, storage.claimable(c, alice, NOW, OLD_PLAYER).size(), "다시 받을 수 있다");
            assertTrue(c.getAutoCommit(), "연결 상태를 되돌린다");
        }
    }

    @Test
    void claimAllRecordsEveryClaimableGift() throws Exception {
        long all = create(null, null);
        long mine = create(alice, null);
        long others = create(bob, null);
        long taken = create(null, null);
        claim(taken, alice, NOW);
        try (var c = db.getConnection()) {
            assertEquals(java.util.List.of(all, mine),
                    storage.claimAll(c, java.util.List.of(all, mine, others, taken), alice, NOW, OLD_PLAYER),
                    "남의 지정 선물과 이미 받은 선물은 건너뛴다");
            assertTrue(storage.claimable(c, alice, NOW, OLD_PLAYER).isEmpty());
        }
    }

    @Test
    void unknownGiftCannotBeClaimed() throws Exception {
        assertFalse(claim(999, alice, NOW));
    }
}
