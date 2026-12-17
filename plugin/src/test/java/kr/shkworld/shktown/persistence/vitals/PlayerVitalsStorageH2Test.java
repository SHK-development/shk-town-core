package kr.shkworld.shktown.persistence.vitals;

import org.h2.jdbcx.JdbcDataSource;

import javax.sql.DataSource;
import java.util.UUID;

class PlayerVitalsStorageH2Test extends PlayerVitalsStorageContract {
    @Override
    DataSource newDatabase() {
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        return db;
    }
}
