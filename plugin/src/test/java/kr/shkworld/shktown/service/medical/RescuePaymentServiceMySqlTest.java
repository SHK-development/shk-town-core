package kr.shkworld.shktown.service.medical;

import kr.shkworld.shktown.testsupport.MySqlTestDatabase;
import org.junit.jupiter.api.Tag;

import javax.sql.DataSource;

@Tag("mysql")
class RescuePaymentServiceMySqlTest extends RescuePaymentServiceContract {
    @Override
    DataSource newDatabase() throws Exception {
        return MySqlTestDatabase.newDatabase();
    }
}
