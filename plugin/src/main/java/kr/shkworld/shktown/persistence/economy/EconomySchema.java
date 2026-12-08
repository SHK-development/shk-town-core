package kr.shkworld.shktown.persistence.economy;

import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.SQLException;
import java.util.List;

/** 경제 거래 테이블 생성. 이벤트 테이블이 거래 테이블을 FK로 참조하므로 순서가 중요하다. */
public final class EconomySchema {
    private EconomySchema() {}

    public static void initialize(DataSource dataSource) throws IOException, SQLException {
        SqlSchema.run(dataSource, List.of("/db/economy_transactions.sql", "/db/economy_transaction_events.sql"));
    }
}
