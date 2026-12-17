package kr.shkworld.shktown.persistence.cityhall;

import kr.shkworld.shktown.testsupport.MySqlTestDatabase;
import org.junit.jupiter.api.Tag;

import javax.sql.DataSource;
import java.sql.SQLException;

@Tag("mysql")
class ArrivalPendingConcurrencyMySqlTest extends ArrivalPendingConcurrencyContract {
    @Override
    DataSource newDatabase() throws SQLException {
        return MySqlTestDatabase.newDatabase();
    }
}
