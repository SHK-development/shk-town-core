package kr.shkworld.shktown.service.market;

import org.h2.jdbcx.JdbcDataSource;

import javax.sql.DataSource;
import java.util.UUID;

class ShopBreakerH2Test extends ShopBreakerContract {
    @Override
    DataSource newDatabase() {
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        return db;
    }
}
