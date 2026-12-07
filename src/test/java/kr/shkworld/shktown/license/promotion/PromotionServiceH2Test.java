package kr.shkworld.shktown.license.promotion;

import org.h2.jdbcx.JdbcDataSource;

import javax.sql.DataSource;
import java.util.UUID;

class PromotionServiceH2Test extends PromotionServiceContract {
    @Override
    DataSource newDatabase() {
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        return db;
    }
}
