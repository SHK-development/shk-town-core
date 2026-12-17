package kr.shkworld.shktown.service.repair;

import kr.shkworld.shktown.persistence.treasury.TreasuryStorage;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 기관 수리비: 예산에서 한 번만 빼고, 없는 계정은 건드리지 않고, 되돌리기도 한 번만 반영한다. */
class RepairBudgetTest {
    private final TreasuryStorage treasury = new TreasuryStorage();
    private final RepairBudget budget = new RepairBudget(treasury);
    private DataSource db;

    @BeforeEach
    void setUp() throws Exception {
        var h2 = new JdbcDataSource();
        h2.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        db = h2;
        treasury.initialize(db);
        try (var c = db.getConnection()) {
            treasury.ensureAccount(c, "police", "경찰", 0);
            kr.shkworld.shktown.persistence.JdbcTransaction.run(c, tx -> treasury.deposit(tx, "police", 3000,
                    kr.shkworld.shktown.core.treasury.TreasuryTypes.Kind.DEPOSIT, "seed", "t", null, 0));
        }
    }

    private long balance(String account) throws SQLException {
        try (var c = db.getConnection()) {
            return treasury.find(c, account).orElseThrow().balance();
        }
    }

    @Test
    void chargesTheBudgetOnce() throws Exception {
        try (var c = db.getConnection()) {
            var first = budget.charge(c, "police", 1000, "repair:a", "police repair", 1);
            var again = budget.charge(c, "police", 1000, "repair:a", "police repair", 1);

            assertTrue(first.charged());
            assertEquals(2000, first.balanceAfter());
            assertEquals(RepairBudget.Charge.DUPLICATE, again.result(), "같은 참조는 두 번 차감하지 않는다");
        }
        assertEquals(2000, balance("police"));
    }

    @Test
    void allowsDeficitWhenBudgetIsShort() throws Exception {
        try (var c = db.getConnection()) {
            var charged = budget.charge(c, "police", 5000, "repair:b", "n", 1);

            assertTrue(charged.charged());
            assertEquals(-2000, charged.balanceAfter(), "R-4: 모자라도 차감(적자 허용)");
        }
    }

    @Test
    void missingAccountChargesNothing() throws Exception {
        try (var c = db.getConnection()) {
            var result = budget.charge(c, "broadcast", 1000, "repair:c", "n", 1);

            assertEquals(RepairBudget.Charge.NO_ACCOUNT, result.result());
            assertTrue(treasury.find(c, "broadcast").isEmpty());
        }
    }

    @Test
    void undoRestoresTheBudgetExactlyOnce() throws Exception {
        try (var c = db.getConnection()) {
            budget.charge(c, "police", 1000, "repair:d", "n", 1);

            assertTrue(budget.undo(c, "police", 1000, "repair:d", "n", 2));
            assertFalse(budget.undo(c, "police", 1000, "repair:d", "n", 3), "되돌리기도 한 번만");
        }
        assertEquals(3000, balance("police"));
    }
}
