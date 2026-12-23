package kr.shkworld.shktown.service.equipment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import kr.shkworld.shktown.core.credit.CreditTypes;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.credit.CreditStorage;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 외형 장비창 해금: 한 번만 결제되고 기록이 남는다. 같은 참조의 동시 결제는 CreditStorage 시험이 본다. */
class LookUnlockTest {
    private final CreditStorage credits = new CreditStorage();
    private final UUID player = UUID.randomUUID();
    private final JdbcDataSource db = new JdbcDataSource();
    private LookUnlock unlock;

    @BeforeEach
    void setUp() throws Exception {
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        credits.initialize(db);
        unlock = new LookUnlock(db, credits);
    }

    private void grant(long amount) throws Exception {
        JdbcTransaction.run(db, c -> credits.grant(c, player, amount, CreditTypes.Kind.GRANT, "t:" + amount, "test", "", 0));
    }

    @Test
    void paysOnceEvenWhenThePriceChanges() throws Exception {
        grant(6_000);

        assertEquals(new CreditTypes.Result(CreditTypes.Outcome.APPLIED, 3_500), unlock.buy(player, 2_500, 1));
        assertEquals(new CreditTypes.Result(CreditTypes.Outcome.DUPLICATE, 3_500), unlock.buy(player, 3_000, 2));
        assertTrue(unlock.unlocked(player));
        assertFalse(unlock.unlocked(UUID.randomUUID()));
    }

    @Test
    void notEnoughCreditsLeavesItLocked() throws Exception {
        grant(2_499);

        assertEquals(new CreditTypes.Result(CreditTypes.Outcome.INSUFFICIENT, 2_499), unlock.buy(player, 2_500, 1));
        assertFalse(unlock.unlocked(player));
    }
}
