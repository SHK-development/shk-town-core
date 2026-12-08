package kr.shkworld.shktown.persistence.economy;

import org.h2.jdbcx.JdbcDataSource;

import javax.sql.DataSource;
import java.util.UUID;

class EconomyTransactionH2Test extends EconomyTransactionContract {
    @Override
    DataSource newDatabase() {
        var db = new JdbcDataSource();
        // DB_CLOSE_DELAY=-1: 연결이 모두 닫혀도 테스트 동안 메모리 DB를 유지한다.
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        return db;
    }

    @Override
    boolean losersMayThrow() {
        return true;
    }
}
