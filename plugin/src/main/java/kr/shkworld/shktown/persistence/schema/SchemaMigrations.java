package kr.shkworld.shktown.persistence.schema;

import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 스키마 버전 기록({@code schema_versions})을 보고 아직 적용하지 않은 이전만 버전 순서로 실행한다.
 *
 * <ul>
 *   <li>이전 하나가 끝나야 그 버전을 기록한다. 실패하면 예외를 던지고 그 뒤 이전은 실행하지 않는다(다음 기동에 다시 시도).</li>
 *   <li>이전은 상태를 확인하고 바꾸므로({@link SchemaChange}) 기록 전에 멈췄거나 두 서버가 함께 실행해도 결과가 같다.
 *       MySQL에서는 이름 잠금({@code GET_LOCK})으로 동시 실행을 한 서버로 줄인다.</li>
 *   <li>DB에 이 코드가 모르는 버전이 있으면(새 JAR 뒤 옛 JAR로 되돌림) 실패하지 않고 결과에 담아 경고하게 한다.</li>
 * </ul>
 */
public final class SchemaMigrations {
    /** 잠금 이름 앞부분. 뒤에 스키마 이름을 붙여 같은 MySQL의 다른 스키마끼리는 기다리지 않게 한다. */
    static final String LOCK = "shktown_schema:";
    private static final int LOCK_WAIT_SECONDS = 30;

    private SchemaMigrations() {}

    /**
     * @param applied        이번에 적용한 버전
     * @param current        적용 뒤 이 코드가 아는 최신 버전 (이전이 없으면 0)
     * @param unknown        DB에만 있는 버전 (이 코드보다 새 JAR이 기록)
     * @param renamed        같은 버전인데 설명이 다른 버전 (서로 다른 브랜치가 같은 번호를 쓴 경우)
     */
    public record Result(List<Integer> applied, int current, List<Integer> unknown, List<Integer> renamed) {
        public Result {
            applied = List.copyOf(applied);
            unknown = List.copyOf(unknown);
            renamed = List.copyOf(renamed);
        }
    }

    /** @throws SchemaMigrationException 잠금을 얻지 못했거나 이전 목록·이전 한 건이 잘못됐거나 실패했다 */
    public static Result migrate(DataSource source, List<Migration> migrations, long now) throws SQLException, IOException {
        try {
            validate(migrations);
        } catch (IllegalArgumentException error) {
            throw new SchemaMigrationException(error.getMessage(), error);
        }
        try (var connection = source.getConnection()) {
            boolean auto = connection.getAutoCommit();
            connection.setAutoCommit(true);
            boolean locked = lock(connection);
            try {
                SqlSchema.run(connection, List.of("/db/schema_versions.sql"));
                Map<Integer, String> recorded = recorded(connection);
                var applied = new ArrayList<Integer>();
                var renamed = new ArrayList<Integer>();
                var change = new SchemaChange(connection);
                for (var migration : migrations) {
                    String description = recorded.get(migration.version());
                    if (description != null) {
                        if (!description.equals(migration.description())) {
                            renamed.add(migration.version());
                        }
                        continue;
                    }
                    apply(migration, change);
                    record(connection, migration, now);
                    applied.add(migration.version());
                }
                int current = migrations.isEmpty() ? 0 : migrations.getLast().version();
                var unknown = recorded.keySet().stream().filter(version -> version > current).toList();
                return new Result(applied, current, unknown, renamed);
            } finally {
                if (locked) {
                    unlock(connection);
                }
                connection.setAutoCommit(auto);
            }
        }
    }

    private static void apply(Migration migration, SchemaChange change) throws SchemaMigrationException {
        try {
            migration.step().apply(change);
        } catch (SQLException | RuntimeException error) {
            throw new SchemaMigrationException("스키마 이전 v" + migration.version() + " (" + migration.description()
                    + ") 실패: " + error.getMessage(), error);
        }
    }

    /** 버전은 1부터 1씩 오른다 (빠진 번호·중복·순서 뒤바뀜은 코드 실수라 기동 전에 막는다). */
    static void validate(List<Migration> migrations) {
        for (int i = 0; i < migrations.size(); i++) {
            if (migrations.get(i).version() != i + 1) {
                throw new IllegalArgumentException("스키마 이전 버전은 1부터 빠짐없이 올라야 합니다: "
                        + (i + 1) + "번째가 v" + migrations.get(i).version());
            }
        }
    }

    private static Map<Integer, String> recorded(Connection connection) throws SQLException {
        var versions = new TreeMap<Integer, String>();
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT version, description FROM schema_versions")) {
            while (rows.next()) {
                versions.put(rows.getInt(1), rows.getString(2));
            }
        }
        return versions;
    }

    private static void record(Connection connection, Migration migration, long now) throws SQLException {
        // 다른 서버가 먼저 기록했으면 그대로 둔다 (이전은 멱등이라 결과가 같다).
        try (var statement = connection.prepareStatement(
                "INSERT IGNORE INTO schema_versions (version, description, applied_at) VALUES (?, ?, ?)")) {
            statement.setInt(1, migration.version());
            statement.setString(2, migration.description());
            statement.setLong(3, now);
            statement.executeUpdate();
        }
    }

    /** MySQL 이름 잠금. H2처럼 지원하지 않으면 잠금 없이 진행한다(이전이 멱등이라 안전). */
    private static boolean lock(Connection connection) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT GET_LOCK(?, ?)")) {
            statement.setString(1, lockName(connection));
            statement.setInt(2, LOCK_WAIT_SECONDS);
            try (var rows = statement.executeQuery()) {
                rows.next();
                int result = rows.getInt(1);
                if (rows.wasNull()) {
                    throw new SchemaMigrationException("스키마 이전 잠금을 확인하지 못했습니다 (GET_LOCK이 NULL)");
                }
                if (result == 1) {
                    return true;
                }
            }
        } catch (SchemaMigrationException error) {
            throw error;
        } catch (SQLException error) {
            return false; // H2 등 GET_LOCK이 없는 DB
        }
        throw new SchemaMigrationException("다른 서버가 스키마 이전을 " + LOCK_WAIT_SECONDS + "초 넘게 붙잡고 있습니다");
    }

    /** MySQL 잠금 이름은 64자까지다. */
    static String lockName(Connection connection) throws SQLException {
        var name = LOCK + connection.getCatalog();
        return name.length() <= 64 ? name : name.substring(0, 64);
    }

    private static void unlock(Connection connection) {
        try (var statement = connection.prepareStatement("SELECT RELEASE_LOCK(?)")) {
            statement.setString(1, lockName(connection));
            statement.executeQuery().close();
        } catch (SQLException ignored) {
            // 연결을 닫으면 잠금도 풀린다.
        }
    }
}
