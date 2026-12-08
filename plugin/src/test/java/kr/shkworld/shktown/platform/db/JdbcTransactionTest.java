package kr.shkworld.shktown.platform.db;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** S9 L2: autoCommit 복원 실패가 트랜잭션 결과(성공한 커밋, 원래 예외)를 덮지 않는다. */
class JdbcTransactionTest {
    /** 호출을 기록하고, restoreFails면 autoCommit(true) 복원에서 예외를 던지는 연결. */
    static Connection connection(List<String> calls, boolean restoreFails) {
        boolean[] autoCommit = {true};
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    calls.add(method.getName() + (args == null ? "" : List.of(args)));
                    return switch (method.getName()) {
                        case "getAutoCommit" -> autoCommit[0];
                        case "setAutoCommit" -> {
                            boolean value = (Boolean) args[0];
                            if (value && restoreFails) {
                                throw new SQLException("restore failed");
                            }
                            autoCommit[0] = value;
                            yield null;
                        }
                        case "commit", "rollback" -> null;
                        default -> throw new UnsupportedOperationException(method.getName());
                    };
                });
    }

    @Test
    void committedResultSurvivesRestoreFailure() throws Exception {
        var calls = new ArrayList<String>();

        var result = JdbcTransaction.run(connection(calls, true), c -> "done");

        assertEquals("done", result);
        assertEquals(List.of("getAutoCommit", "setAutoCommit[false]", "commit", "setAutoCommit[true]"), calls);
    }

    @Test
    void originalFailureIsThrownWithRestoreFailureSuppressed() {
        var calls = new ArrayList<String>();
        var original = new SQLException("work failed");

        var thrown = assertThrows(SQLException.class,
                () -> JdbcTransaction.run(connection(calls, true), c -> { throw original; }));

        assertSame(original, thrown);
        assertEquals("restore failed", thrown.getSuppressed()[0].getMessage());
        assertEquals(List.of("getAutoCommit", "setAutoCommit[false]", "rollback", "setAutoCommit[true]"), calls);
    }

    @Test
    void autoCommitIsRestoredOnSuccess() throws Exception {
        var calls = new ArrayList<String>();

        JdbcTransaction.run(connection(calls, false), c -> 1);

        assertEquals("setAutoCommit[true]", calls.get(calls.size() - 1));
    }
}
