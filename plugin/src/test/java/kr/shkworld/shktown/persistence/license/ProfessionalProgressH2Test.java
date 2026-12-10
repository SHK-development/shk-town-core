package kr.shkworld.shktown.persistence.license;

import org.h2.jdbcx.JdbcDataSource;

import javax.sql.DataSource;
import java.util.UUID;

class ProfessionalProgressH2Test extends ProfessionalProgressContract {
    @Override
    DataSource newDatabase() {
        var h2 = new JdbcDataSource();
        h2.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        return h2;
    }
}
