package kr.shkworld.shktown.persistence;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * DB 트랜잭션 경계의 유일한 소유자.
 *
 * <p>저장소(예: EconomyTransactionRepository)는 commit/rollback을 하지 않는다. 작업 중 예외가 하나라도
 * 나면 여기서 전체를 롤백하고 예외를 다시 던진다. 그래서 "상태 UPDATE는 됐는데 이벤트 INSERT는 실패" 같은
 * 반쪽 결과가 커밋되지 않는다 (economy.md 7.5 규칙 1).
 *
 * <p>메인 스레드에서 호출하지 않는다 (블로킹 I/O).
 *
 * <p>커밋된 뒤에만 할 일(서버 로그 등)은 작업 안에서 {@link #afterCommit}으로 맡긴다. 롤백되면 버린다.
 */
public final class JdbcTransaction {
    private static final Logger LOGGER = Logger.getLogger(JdbcTransaction.class.getName());
    /** 이 스레드에서 트랜잭션을 연 연결과 그 커밋 뒤 할 일. 연결은 동일성으로 구분한다 (프록시 연결의 equals를 부르지 않는다). */
    private static final ThreadLocal<IdentityHashMap<Connection, List<Runnable>>> AFTER_COMMIT =
            ThreadLocal.withInitial(IdentityHashMap::new);

    @FunctionalInterface
    public interface Work<T> {
        T run(Connection connection) throws SQLException;
    }

    private JdbcTransaction() {}

    public static <T> T run(DataSource dataSource, Work<T> work) throws SQLException {
        try (var connection = dataSource.getConnection()) {
            return run(connection, work);
        }
    }

    /**
     * 이미 연 연결로 트랜잭션 하나를 실행한다. 연결을 닫지 않으며 원래 autoCommit 값으로 되돌린다.
     *
     * <p>커밋이 끝난 뒤 autoCommit 복원이 실패해도 결과를 돌려준다 (이미 커밋된 결과를 "기록 실패"로 보고하지 않도록).
     * 복원에 실패한 연결은 풀이 검증·폐기한다. 작업이 실패한 경우에는 원래 예외를 던지고 복원 실패는 덧붙인다.
     */
    public static <T> T run(Connection connection, Work<T> work) throws SQLException {
        var open = AFTER_COMMIT.get();
        // 같은 연결로 안쪽에서 다시 부르면 커밋 뒤 할 일은 바깥 트랜잭션이 끝날 때 한다
        boolean outermost = !open.containsKey(connection);
        if (outermost) {
            open.put(connection, new ArrayList<>());
        }
        List<Runnable> actions = null;
        T result;
        try {
            result = transaction(connection, work);
        } finally {
            if (outermost) {
                actions = open.remove(connection);
                if (open.isEmpty()) {
                    AFTER_COMMIT.remove();
                }
            }
        }
        if (actions != null) {
            for (var action : actions) {
                try {
                    action.run();
                } catch (RuntimeException e) {
                    // 커밋은 끝났다. 뒤처리 실패를 "기록 실패"로 돌려주지 않는다
                    LOGGER.log(Level.WARNING, "커밋 뒤 처리 실패", e);
                }
            }
        }
        return result;
    }

    /**
     * 이 연결의 트랜잭션({@link #run})이 커밋된 뒤 할 일. 롤백되면 하지 않는다. 트랜잭션 밖(autoCommit)에서 부르면
     * 바로 한다: 그 변경은 이미 반영됐다.
     */
    public static void afterCommit(Connection connection, Runnable action) {
        var actions = AFTER_COMMIT.get().get(connection);
        if (actions == null) {
            AFTER_COMMIT.remove();
            action.run();
            return;
        }
        actions.add(action);
    }

    private static <T> T transaction(Connection connection, Work<T> work) throws SQLException {
        boolean autoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        T result;
        try {
            result = work.run(connection);
            connection.commit();
        } catch (SQLException | RuntimeException | Error e) {
            try {
                connection.rollback();
            } catch (SQLException rollbackFailure) {
                e.addSuppressed(rollbackFailure);
            }
            try {
                connection.setAutoCommit(autoCommit);
            } catch (SQLException restoreFailure) {
                e.addSuppressed(restoreFailure);
            }
            throw e;
        }
        try {
            connection.setAutoCommit(autoCommit);
        } catch (SQLException ignored) {
            // 커밋은 끝났다. 연결 상태 이상은 풀이 처리한다.
        }
        return result;
    }
}
