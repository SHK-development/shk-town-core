package kr.shkworld.shktown.economy;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.List;

/** 경제 거래 테이블 생성. 이벤트 테이블이 거래 테이블을 FK로 참조하므로 순서가 중요하다. */
public final class EconomySchema {
    private static final List<String> FILES = List.of(
            "/db/economy_transactions.sql",
            "/db/economy_transaction_events.sql"
    );

    private EconomySchema() {}

    public static void initialize(DataSource dataSource) throws IOException, SQLException {
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            for (var path : FILES) {
                try (var schema = EconomySchema.class.getResourceAsStream(path)) {
                    if (schema == null) {
                        throw new IOException("경제 거래 테이블 정의를 찾을 수 없습니다: " + path);
                    }
                    statement.execute(new String(schema.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
        }
    }
}
