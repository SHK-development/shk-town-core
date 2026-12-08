package kr.shkworld.shktown.persistence.market;

import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.SQLException;
import java.util.List;

/** 상점 차단기 테이블 생성. 이벤트 테이블이 상태 테이블을 FK로 참조하므로 순서가 중요하다. */
public final class MarketSchema {
    private MarketSchema() {}

    public static void initialize(DataSource dataSource) throws IOException, SQLException {
        SqlSchema.run(dataSource, List.of("/db/market_breaker.sql", "/db/market_breaker_events.sql"));
    }
}
