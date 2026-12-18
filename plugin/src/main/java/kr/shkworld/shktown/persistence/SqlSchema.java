package kr.shkworld.shktown.persistence;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/**
 * 리소스의 {@code db/*.sql}을 순서대로 실행한다. 파일 하나에 문장 하나, 재실행 안전({@code IF NOT EXISTS})이어야 한다.
 * 표 정의는 늘 최신 모양이다. 이미 있는 표의 모양을 바꾸는 일은 {@code persistence.schema.SchemaHistory}의 이전이 맡는다.
 */
public final class SqlSchema {
    private SqlSchema() {}

    public static void run(DataSource dataSource, List<String> resourcePaths) throws IOException, SQLException {
        try (var connection = dataSource.getConnection()) {
            run(connection, resourcePaths);
        }
    }

    public static void run(Connection connection, List<String> resourcePaths) throws IOException, SQLException {
        try (var statement = connection.createStatement()) {
            for (var path : resourcePaths) {
                try (var schema = SqlSchema.class.getResourceAsStream(path)) {
                    if (schema == null) {
                        throw new IOException("테이블 정의를 찾을 수 없습니다: " + path);
                    }
                    statement.execute(new String(schema.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
        }
    }
}
