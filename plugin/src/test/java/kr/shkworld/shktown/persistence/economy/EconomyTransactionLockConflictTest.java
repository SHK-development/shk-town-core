package kr.shkworld.shktown.persistence.economy;

import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository.BeginResult;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

import static kr.shkworld.shktown.persistence.economy.EconomyTransactionContract.NOW;
import static kr.shkworld.shktown.persistence.economy.EconomyTransactionContract.playerEvent;
import static kr.shkworld.shktown.persistence.economy.EconomyTransactionContract.promotion;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 동시 중복 거래 시작에서 중복 키 오류 뒤 잠금 읽기가 교착으로 끝나는 경우 (QA T-QA-033, MySQL에서 동시 송금 확정으로
 * 재현). 실제 교착은 경쟁 조건이라 매번 나지 않으므로, 잠금 읽기(FOR UPDATE)만 지정한 SQLException을 던지게 해 분기를
 * 직접 확인한다.
 */
class EconomyTransactionLockConflictTest {
    private final EconomyTransactionRepository repository = new EconomyTransactionRepository();
    private JdbcDataSource db;

    @BeforeEach
    void setUp() throws Exception {
        db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        EconomySchema.initialize(db);
    }

    @Test
    void deadlockAfterDedupeViolationIsReportedAsDuplicate() throws Exception {
        var duplicate = beginDuplicateWhileLockReadFails(new SQLException("Deadlock found", "40001", 1213));
        assertEquals(new BeginResult.Duplicate(Optional.empty()), duplicate, "상대 거래 ID는 모르지만 중복이다");
    }

    @Test
    void lockWaitTimeoutAfterDedupeViolationIsReportedAsDuplicate() throws Exception {
        var duplicate = beginDuplicateWhileLockReadFails(new SQLException("Lock wait timeout exceeded", "HY000", 1205));
        assertEquals(new BeginResult.Duplicate(Optional.empty()), duplicate);
    }

    @Test
    void otherLookupFailuresAreNotHidden() throws Exception {
        var failure = new SQLException("connection lost", "08S01", 0);
        var thrown = assertThrows(SQLException.class, () -> beginDuplicateWhileLockReadFails(failure));
        assertSame(failure, thrown, "잠금 충돌이 아닌 오류는 중복으로 바꾸지 않는다");
    }

    /** 같은 업무 키의 미완료 거래가 있는 상태에서, 잠금 읽기가 failure로 끝나는 연결로 다시 시작해 본다. */
    private BeginResult beginDuplicateWhileLockReadFails(SQLException failure) throws Exception {
        var player = UUID.randomUUID();
        var first = promotion(player, 5);
        JdbcTransaction.run(db, c -> repository.begin(c, first, playerEvent(first), NOW));
        var second = promotion(player, 5);
        try (var real = db.getConnection()) {
            return JdbcTransaction.run(failingLockReads(real, failure),
                    c -> repository.begin(c, second, playerEvent(second), NOW));
        }
    }

    private static Connection failingLockReads(Connection real, SQLException failure) {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("prepareStatement") && args != null && args.length == 1
                            && args[0] instanceof String sql && sql.contains("FOR UPDATE")) {
                        var statement = (PreparedStatement) invoke(method, real, args);
                        return failingQueries(statement, failure);
                    }
                    return invoke(method, real, args);
                });
    }

    private static PreparedStatement failingQueries(PreparedStatement real, SQLException failure) {
        return (PreparedStatement) Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),
                new Class<?>[]{PreparedStatement.class}, (proxy, method, args) -> {
                    if (method.getName().equals("executeQuery")) {
                        throw failure;
                    }
                    return invoke(method, real, args);
                });
    }

    private static Object invoke(java.lang.reflect.Method method, Object target, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }
}
