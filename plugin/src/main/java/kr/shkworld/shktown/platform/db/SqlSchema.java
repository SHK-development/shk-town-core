package kr.shkworld.shktown.platform.db;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.List;

/** 리소스의 {@code db/*.sql}을 순서대로 실행한다. 파일 하나에 문장 하나, 재실행 안전({@code IF NOT EXISTS})이어야 한다. */
public final class SqlSchema {
    private SqlSchema() {}

    public static void run(DataSource dataSource, List<String> resourcePaths) throws IOException, SQLException {
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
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
