package kr.shkworld.shktown.core.pawn;

import kr.shkworld.shktown.core.pawn.PawnAccess.Spot;
import kr.shkworld.shktown.core.pawn.PawnAccess.Verdict;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** /전당포 명령 사용 조건: 최근에 화면을 연 사람만, 연 자리 근처에서만. 쓸 때마다 시간은 늘어나고 기준 자리는 늘어나지 않는다. */
class PawnAccessTest {
    private static final UUID PLAYER = UUID.randomUUID();
    private static final Spot SHOP = new Spot("world", 100, 64, 100);
    private final PawnAccess access = new PawnAccess(60_000, 8);

    @Test
    void refusesWithoutAnOpenScreen() {
        assertEquals(Verdict.NO_SESSION, access.check(PLAYER, SHOP, 0));
    }

    @Test
    void allowsNearTheShopAndRefusesFarAwayOrOtherWorlds() {
        access.opened(PLAYER, SHOP, 0);
        assertEquals(Verdict.OK, access.check(PLAYER, new Spot("world", 105, 64, 106), 1_000));
        assertEquals(Verdict.TOO_FAR, access.check(PLAYER, new Spot("world", 100, 64, 109), 2_000));
        assertEquals(Verdict.TOO_FAR, access.check(PLAYER, new Spot("world_nether", 100, 64, 100), 3_000));
    }

    @Test
    void sessionExpiresAfterTheLastUseNotTheOpen() {
        access.opened(PLAYER, SHOP, 0);
        assertEquals(Verdict.OK, access.check(PLAYER, SHOP, 50_000));
        assertEquals(Verdict.OK, access.check(PLAYER, SHOP, 100_000), "사용 때마다 갱신");
        assertEquals(Verdict.NO_SESSION, access.check(PLAYER, SHOP, 161_000));
        assertEquals(Verdict.NO_SESSION, access.check(PLAYER, SHOP, 161_001), "만료되면 지워진다");
    }

    @Test
    void renewalKeepsTheOriginalSpotSoWalkingAwayStepByStepDoesNotWork() {
        access.opened(PLAYER, SHOP, 0);
        assertEquals(Verdict.OK, access.check(PLAYER, new Spot("world", 106, 64, 100), 1_000));
        assertEquals(Verdict.TOO_FAR, access.check(PLAYER, new Spot("world", 112, 64, 100), 2_000));
    }

    @Test
    void reopeningMovesTheOriginAndForgetEndsTheSession() {
        access.opened(PLAYER, SHOP, 0);
        access.opened(PLAYER, new Spot("world", 500, 64, 500), 1_000);
        assertEquals(Verdict.TOO_FAR, access.check(PLAYER, SHOP, 2_000));
        assertEquals(Verdict.OK, access.check(PLAYER, new Spot("world", 500, 64, 502), 3_000));

        access.forget(PLAYER);
        assertEquals(Verdict.NO_SESSION, access.check(PLAYER, SHOP, 4_000));
    }

    @Test
    void sessionsAreSeparatePerPlayer() {
        access.opened(PLAYER, SHOP, 0);
        assertEquals(Verdict.NO_SESSION, access.check(UUID.randomUUID(), SHOP, 1));
    }

    @Test
    void rejectsNonPositiveLimits() {
        assertThrows(IllegalArgumentException.class, () -> new PawnAccess(0, 8));
        assertThrows(IllegalArgumentException.class, () -> new PawnAccess(1000, 0));
    }

    @Test
    void newLimitsApplyToOpenSessions() {
        access.opened(PLAYER, SHOP, 0);
        access.limits(10_000, 2);
        assertEquals(Verdict.TOO_FAR, access.check(PLAYER, new Spot("world", 104, 64, 100), 1_000));
        assertEquals(Verdict.NO_SESSION, access.check(PLAYER, SHOP, 11_001));
    }
}
