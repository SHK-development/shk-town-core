package kr.shkworld.shktown.market;

import kr.shkworld.shktown.platform.db.MySqlTestDatabase;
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
