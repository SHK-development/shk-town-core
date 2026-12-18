package kr.shkworld.shktown.persistence.schema;

import kr.shkworld.shktown.persistence.SqlSchema;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 이전에서 쓸 수 있는 스키마 변경. 모두 현재 상태를 먼저 확인하므로 몇 번 실행해도 결과가 같고, 기존 행의 값을 바꾸지 않는다.
 * 대상 표가 아직 없으면(새 DB) 아무것도 하지 않는다: 그 표는 뒤에 최신 정의({@code db/*.sql})로 만들어진다.
 * MySQL 8.4와 테스트용 H2(MySQL 모드)에서 같게 동작한다.
 */
public final class SchemaChange {
    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]{0,63}");

    private final Connection connection;

    SchemaChange(Connection connection) {
        this.connection = connection;
    }

    /** 표 정의 리소스({@code CREATE TABLE IF NOT EXISTS})를 실행한다. */
    public void createTable(String resourcePath) throws SQLException {
        try {
            SqlSchema.run(connection, List.of(resourcePath));
        } catch (IOException e) {
            throw new SQLException(e.getMessage(), e);
        }
    }

    /**
     * 열을 더한다. 기존 행은 {@code definition}의 기본값을 받으므로 NOT NULL 열에는 DEFAULT가 있어야 한다.
     * @return 실제로 더했으면 true
     */
    public boolean addColumn(String table, String column, String definition) throws SQLException {
        name(table);
        name(column);
        String upper = definition.toUpperCase(Locale.ROOT);
        if (upper.contains("NOT NULL") && !upper.contains("DEFAULT")) {
            throw new IllegalArgumentException("기존 행이 있는 표에 기본값 없는 NOT NULL 열은 더할 수 없습니다: " + table + "." + column);
        }
        if (!tableExists(connection, table) || columnExists(table, column)) {
            return false;
        }
        execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
        return true;
    }

    /** 일반(고유 아님) 색인을 더한다. 고유 색인은 기존 중복 행 때문에 실패할 수 있어 여기서 만들지 않는다. */
    public boolean addIndex(String table, String index, String... columns) throws SQLException {
        name(table);
        name(index);
        if (columns.length == 0) {
            throw new IllegalArgumentException("색인 열이 없습니다: " + index);
        }
        for (var column : columns) {
            name(column);
        }
        if (!tableExists(connection, table) || indexExists(table, index)) {
            return false;
        }
        execute("CREATE INDEX " + index + " ON " + table + " (" + String.join(", ", columns) + ")");
        return true;
    }

    /**
     * CHECK 제약을 없앤다 (제약을 푸는 쪽이라 기존 행에 영향이 없다). 같은 이름이 CHECK가 아닌 제약(UNIQUE·FOREIGN KEY 등)이면
     * 거부한다: MySQL의 DROP CONSTRAINT는 종류를 가리지 않고 지우기 때문이다.
     */
    public boolean dropCheck(String table, String constraint) throws SQLException {
        name(table);
        name(constraint);
        if (!checkExists(table, constraint)) {
            return false;
        }
        execute("ALTER TABLE " + table + " DROP CONSTRAINT " + constraint);
        return true;
    }

    /** 표가 있는지 본다 (MySQL은 소문자, H2는 대문자로 저장할 수 있어 둘 다 확인). */
    public static boolean tableExists(Connection connection, String table) throws SQLException {
        var meta = connection.getMetaData();
        for (var name : List.of(table, table.toUpperCase(Locale.ROOT))) {
            try (var rows = meta.getTables(connection.getCatalog(), null, name, new String[]{"TABLE"})) {
                if (rows.next()) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean columnExists(String table, String column) throws SQLException {
        var meta = connection.getMetaData();
        for (var t : List.of(table, table.toUpperCase(Locale.ROOT))) {
            for (var c : List.of(column, column.toUpperCase(Locale.ROOT))) {
                try (var rows = meta.getColumns(connection.getCatalog(), null, t, c)) {
                    if (rows.next()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean indexExists(String table, String index) throws SQLException {
        var meta = connection.getMetaData();
        for (var t : List.of(table, table.toUpperCase(Locale.ROOT))) {
            try (var rows = meta.getIndexInfo(connection.getCatalog(), null, t, false, false)) {
                while (rows.next()) {
                    if (index.equalsIgnoreCase(rows.getString("INDEX_NAME"))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** 표의 제약 중 이 이름이 있으면 true. 있는데 CHECK가 아니면 IllegalArgumentException. */
    private boolean checkExists(String table, String constraint) throws SQLException {
        try (var statement = connection.prepareStatement("""
                SELECT constraint_type FROM information_schema.table_constraints
                WHERE UPPER(constraint_schema) = UPPER(SCHEMA()) AND UPPER(table_name) = ?
                  AND UPPER(constraint_name) = ?""")) {
            statement.setString(1, table.toUpperCase(Locale.ROOT));
            statement.setString(2, constraint.toUpperCase(Locale.ROOT));
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return false;
                }
                var type = rows.getString(1);
                if (!"CHECK".equalsIgnoreCase(type)) {
                    throw new IllegalArgumentException("CHECK 제약이 아니라 지우지 않습니다: " + table + "." + constraint + " (" + type + ")");
                }
                return true;
            }
        }
    }

    private void execute(String sql) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static void name(String name) {
        if (name == null || !NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("표·열·색인 이름은 소문자 영문·숫자·밑줄이어야 합니다: " + name);
        }
    }
}
