package kr.shkworld.shktown.service.market;

import kr.shkworld.shktown.testsupport.MySqlTestDatabase;
import org.junit.jupiter.api.Tag;

import javax.sql.DataSource;
import java.sql.SQLException;

@Tag("mysql")
class ShopBreakerMySqlTest extends ShopBreakerContract {
    @Override
    DataSource newDatabase() throws SQLException {
        return MySqlTestDatabase.newDatabase();
    }
}
