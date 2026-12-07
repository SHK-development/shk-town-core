package kr.shkworld.shktown.platform.db;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * DB 트랜잭션 경계의 유일한 소유자.
 *
 * <p>저장소(예: EconomyTransactionRepository)는 commit/rollback을 하지 않는다. 작업 중 예외가 하나라도
 * 나면 여기서 전체를 롤백하고 예외를 다시 던진다. 그래서 "상태 UPDATE는 됐는데 이벤트 INSERT는 실패" 같은
 * 반쪽 결과가 커밋되지 않는다 (economy.md 7.5 규칙 1).
 *
 * <p>메인 스레드에서 호출하지 않는다 (블로킹 I/O).
 */
public final class JdbcTransaction {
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

    /** 이미 연 연결로 트랜잭션 하나를 실행한다. 연결을 닫지 않으며 원래 autoCommit 값으로 되돌린다. */
    public static <T> T run(Connection connection, Work<T> work) throws SQLException {
        boolean autoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            T result = work.run(connection);
            connection.commit();
            return result;
        } catch (SQLException | RuntimeException | Error e) {
            try {
                connection.rollback();
            } catch (SQLException rollbackFailure) {
                e.addSuppressed(rollbackFailure);
            }
            throw e;
        } finally {
            connection.setAutoCommit(autoCommit);
        }
    }
}
