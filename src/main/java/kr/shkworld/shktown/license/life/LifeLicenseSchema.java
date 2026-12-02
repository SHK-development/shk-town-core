package kr.shkworld.shktown.license.life;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.List;

public final class LifeLicenseSchema {
    private LifeLicenseSchema() {}

    public static void initialize(DataSource dataSource) throws IOException, SQLException {
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            for (var path : List.of("/db/player_licenses.sql", "/db/life_license_progress.sql")) {
                try (var schema = LifeLicenseSchema.class.getResourceAsStream(path)) {
                    if (schema == null) {
                        throw new IOException("라이센스 테이블 정의를 찾을 수 없습니다: " + path);
                    }
                    statement.execute(new String(schema.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
        }
    }
}
