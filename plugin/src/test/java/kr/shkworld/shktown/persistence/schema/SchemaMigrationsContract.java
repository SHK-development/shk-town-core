package kr.shkworld.shktown.persistence.schema;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 스키마 버전 관리의 약속: 안 한 이전만 한 번 실행하고 기록한다, 실패한 이전은 기록하지 않는다,
 * 기존 행의 값은 바뀌지 않는다, 같은 변경을 두 번 해도 결과가 같다, 새 JAR이 남긴 버전은 경고만 한다.
 */
abstract class SchemaMigrationsContract {
    abstract DataSource newDatabase() throws Exception;

    private static final long NOW = 1_000L;
    private DataSource db;

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
    }

    private void sql(String statement) throws SQLException {
        try (var c = db.getConnection(); var s = c.createStatement()) {
            s.execute(statement);
        }
    }

    private List<String> rows(String query) throws SQLException {
        var out = new ArrayList<String>();
        try (var c = db.getConnection(); var s = c.createStatement(); var r = s.executeQuery(query)) {
            int columns = r.getMetaData().getColumnCount();
            while (r.next()) {
                var row = new StringBuilder();
                for (int i = 1; i <= columns; i++) {
                    row.append(i > 1 ? "|" : "").append(r.getString(i));
                }
                out.add(row.toString());
            }
        }
        return out;
    }

    private void sample() throws SQLException {
        sql("CREATE TABLE sample (id INT NOT NULL, name VARCHAR(16) NOT NULL, PRIMARY KEY (id))");
        sql("INSERT INTO sample (id, name) VALUES (1, 'a'), (2, 'b')");
    }

    @Test
    void appliesPendingMigrationsOnceInOrderAndRecordsThem() throws Exception {
        var order = new ArrayList<Integer>();
        var history = List.of(
                new Migration(1, "one", change -> order.add(1)),
                new Migration(2, "two", change -> order.add(2)));

        var first = SchemaMigrations.migrate(db, history, NOW);
        var second = SchemaMigrations.migrate(db, history, NOW + 1);

        assertEquals(List.of(1, 2), first.applied());
        assertEquals(List.of(), second.applied(), "기록된 이전은 다시 실행하지 않는다");
        assertEquals(List.of(1, 2), order);
        assertEquals(2, second.current());
        assertEquals(List.of("1|one|1000", "2|two|1000"), rows("SELECT version, description, applied_at FROM schema_versions ORDER BY version"));
    }

    @Test
    void newMigrationAddedLaterRunsAlone() throws Exception {
        var runs = new AtomicInteger();
        SchemaMigrations.migrate(db, List.of(new Migration(1, "one", change -> runs.incrementAndGet())), NOW);

        var result = SchemaMigrations.migrate(db, List.of(
                new Migration(1, "one", change -> runs.incrementAndGet()),
                new Migration(2, "two", change -> runs.incrementAndGet())), NOW);

        assertEquals(List.of(2), result.applied());
        assertEquals(2, runs.get());
    }

    @Test
    void failedMigrationIsNotRecordedAndStopsLaterOnes() throws Exception {
        var ran = new ArrayList<Integer>();
        var history = List.of(
                new Migration(1, "one", change -> ran.add(1)),
                new Migration(2, "boom", change -> { throw new SQLException("실패 주입"); }),
                new Migration(3, "three", change -> ran.add(3)));

        var error = assertThrows(SchemaMigrationException.class, () -> SchemaMigrations.migrate(db, history, NOW));

        assertTrue(error.getMessage().startsWith("스키마 이전 v2 (boom) 실패: 실패 주입"), error.getMessage());
        assertEquals(List.of(1), ran, "실패 뒤 이전은 실행하지 않는다");
        assertEquals(List.of("1"), rows("SELECT version FROM schema_versions"), "실패한 버전은 기록하지 않아 다음 기동에 다시 시도한다");
    }

    @Test
    void newerVersionsFromNewerJarAreReportedNotFatal() throws Exception {
        SchemaMigrations.migrate(db, List.of(
                new Migration(1, "one", change -> {}),
                new Migration(2, "two", change -> {})), NOW);

        var older = SchemaMigrations.migrate(db, List.of(new Migration(1, "one", change -> {})), NOW);

        assertEquals(List.of(2), older.unknown());
        assertEquals(1, older.current());
    }

    @Test
    void sameVersionWithDifferentDescriptionIsReported() throws Exception {
        SchemaMigrations.migrate(db, List.of(new Migration(1, "branch A", change -> {})), NOW);

        var result = SchemaMigrations.migrate(db, List.of(new Migration(1, "branch B", change -> fail("다시 실행하면 안 된다"))), NOW);

        assertEquals(List.of(1), result.renamed());
    }

    @Test
    void addColumnKeepsExistingRowsAndIsIdempotent() throws Exception {
        sample();
        var history = List.of(new Migration(1, "add note",
                change -> change.addColumn("sample", "note", "VARCHAR(8) NOT NULL DEFAULT 'x'")));

        SchemaMigrations.migrate(db, history, NOW);
        sql("DELETE FROM schema_versions");
        SchemaMigrations.migrate(db, history, NOW);

        assertEquals(List.of("1|a|x", "2|b|x"), rows("SELECT id, name, note FROM sample ORDER BY id"));
    }

    @Test
    void notNullColumnWithoutDefaultIsRefused() throws Exception {
        sample();
        var history = List.of(new Migration(1, "bad", change -> change.addColumn("sample", "note", "INT NOT NULL")));

        var error = assertThrows(SchemaMigrationException.class, () -> SchemaMigrations.migrate(db, history, NOW));
        assertInstanceOf(IllegalArgumentException.class, error.getCause());
        assertEquals(List.of(), rows("SELECT version FROM schema_versions"));
    }

    @Test
    void changesOnMissingTableAreSkippedSoFreshDatabasesGetTheLatestDefinition() throws Exception {
        var added = new ArrayList<Boolean>();
        SchemaMigrations.migrate(db, List.of(new Migration(1, "absent",
                change -> {
                    added.add(change.addColumn("absent", "note", "INT NULL"));
                    added.add(change.addIndex("absent", "idx_absent_note", "note"));
                })), NOW);

        assertEquals(List.of(false, false), added);
        assertEquals(List.of("1"), rows("SELECT version FROM schema_versions"));
    }

    @Test
    void addIndexIsIdempotentAndKeepsRows() throws Exception {
        sample();
        var history = List.of(new Migration(1, "index", change -> change.addIndex("sample", "idx_sample_name", "name")));

        SchemaMigrations.migrate(db, history, NOW);
        sql("DELETE FROM schema_versions");
        SchemaMigrations.migrate(db, history, NOW);

        assertEquals(List.of("1|a", "2|b"), rows("SELECT id, name FROM sample ORDER BY id"));
    }

    @Test
    void dropCheckLoosensConstraintWithoutTouchingRows() throws Exception {
        sql("CREATE TABLE treasury_accounts (account_id VARCHAR(32) NOT NULL, display_name VARCHAR(48) NOT NULL,"
                + " balance BIGINT NOT NULL DEFAULT 0, created_at BIGINT NOT NULL, PRIMARY KEY (account_id))");
        sql("ALTER TABLE treasury_accounts ADD CONSTRAINT chk_treasury_balance CHECK (balance >= 0)");
        sql("INSERT INTO treasury_accounts VALUES ('treasury', '국고', 500, 1)");

        var result = SchemaMigrations.migrate(db, SchemaHistory.MIGRATIONS.subList(0, 1), NOW);
        sql("UPDATE treasury_accounts SET balance = -1 WHERE account_id = 'treasury'");

        assertEquals(List.of(1), result.applied());
        assertEquals(List.of("treasury|국고|-1"), rows("SELECT account_id, display_name, balance FROM treasury_accounts"));
    }

    /** 운영 중인 서버의 심기 기록은 그대로 남고, 씨앗을 돌려받지 않은 작물로 본다. */
    @Test
    void existingCropsAreMarkedAsNotReturned() throws Exception {
        sql("CREATE TABLE farm_crops (world VARCHAR(64) NOT NULL, x INT NOT NULL, y INT NOT NULL, z INT NOT NULL,"
                + " plot_id VARCHAR(64) NOT NULL, player_uuid CHAR(36) NOT NULL, crop_id VARCHAR(64) NOT NULL,"
                + " planted_at BIGINT NOT NULL, PRIMARY KEY (world, x, y, z))");
        sql("INSERT INTO farm_crops VALUES ('farm', 1, 2, 3, 'A1', 'p', 'soybean', 10)");

        SchemaMigrations.migrate(db, SchemaHistory.MIGRATIONS, NOW);

        assertEquals(1, rows("SELECT x FROM farm_crops WHERE seed_kept = FALSE AND planted_at = 10").size());
    }

    @Test
    void dropCheckRefusesNonCheckConstraintAndIgnoresOtherTables() throws Exception {
        sample();
        sql("ALTER TABLE sample ADD CONSTRAINT uk_sample_name UNIQUE (name)");
        sql("CREATE TABLE other (id INT NOT NULL, PRIMARY KEY (id))");

        assertThrows(SchemaMigrationException.class, () -> SchemaMigrations.migrate(db,
                List.of(new Migration(1, "bad", change -> change.dropCheck("sample", "uk_sample_name"))), NOW));
        var elsewhere = new ArrayList<Boolean>();
        SchemaMigrations.migrate(db, List.of(new Migration(1, "other table",
                change -> elsewhere.add(change.dropCheck("other", "uk_sample_name")))), NOW);

        assertEquals(List.of(false), elsewhere, "다른 표의 같은 이름 제약은 건드리지 않는다");
        assertThrows(SQLException.class, () -> sql("INSERT INTO sample (id, name) VALUES (3, 'a')"), "고유 제약은 남아 있다");
    }

    @Test
    void realHistoryOnFreshDatabaseOnlyRecordsVersions() throws Exception {
        var result = SchemaMigrations.migrate(db, SchemaHistory.MIGRATIONS, NOW);

        assertEquals(SchemaHistory.MIGRATIONS.size(), result.applied().size());
        assertEquals(SchemaHistory.MIGRATIONS.size(), rows("SELECT version FROM schema_versions").size());
    }
}
