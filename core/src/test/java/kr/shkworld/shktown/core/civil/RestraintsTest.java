package kr.shkworld.shktown.core.civil;

import kr.shkworld.shktown.core.civil.Restraints.Cuffing;
import kr.shkworld.shktown.core.civil.Restraints.State;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RestraintsTest {
    private final Restraints restraints = new Restraints();
    private final UUID player = new UUID(0, 1);

    @Test
    void aStunnedPlayerIsHelplessOnlyUntilTheTimeEnds() {
        restraints.stun(player, 2_000, 0);
        assertEquals(State.HELPLESS, restraints.state(player, 1_999));
        assertEquals(1, restraints.remaining(player, 1_999));
        assertEquals(State.FREE, restraints.state(player, 2_000));
        assertEquals(0, restraints.remaining(player, 2_000));
    }

    @Test
    void stunningAnArrestedPlayerDoesNotShortenTheArrest() {
        restraints.arrest(player, 60_000);
        restraints.stun(player, 3_000, 1_000);
        assertEquals(State.ARRESTED, restraints.state(player, 59_999));
    }

    @Test
    void handcuffsNeedAHelplessOrFaintedPlayerWithAnOmen() {
        assertEquals(Cuffing.NOT_HELPLESS, restraints.cuffing(player, false, true, 0));
        assertEquals(Cuffing.ALLOWED, restraints.cuffing(player, true, true, 0), "기절한 사람");
        assertEquals(Cuffing.NO_OMEN, restraints.cuffing(player, true, false, 0));
        restraints.stun(player, 2_000, 0);
        assertEquals(Cuffing.ALLOWED, restraints.cuffing(player, false, true, 1_000), "무방비인 사람");
        assertEquals(Cuffing.NO_OMEN, restraints.cuffing(player, false, false, 1_000));
        restraints.arrest(player, 61_000);
        assertEquals(Cuffing.ALREADY_ARRESTED, restraints.cuffing(player, true, true, 1_000));
    }

    @Test
    void releasingLetsThePlayerMoveAtOnce() {
        restraints.arrest(player, 60_000);
        restraints.release(player);
        assertEquals(State.FREE, restraints.state(player, 1));
    }
}
