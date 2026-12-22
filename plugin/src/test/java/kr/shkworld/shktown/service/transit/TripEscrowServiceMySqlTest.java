package kr.shkworld.shktown.service.transit;

import kr.shkworld.shktown.testsupport.MySqlTestDatabase;
import org.junit.jupiter.api.Tag;

import javax.sql.DataSource;

@Tag("mysql")
class TripEscrowServiceMySqlTest extends TripEscrowServiceContract {
    @Override
    DataSource newDatabase() throws Exception {
        return MySqlTestDatabase.newDatabase();
    }
}
