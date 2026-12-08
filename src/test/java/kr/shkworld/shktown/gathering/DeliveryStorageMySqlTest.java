package kr.shkworld.shktown.gathering;

import kr.shkworld.shktown.platform.db.MySqlTestDatabase;
import org.junit.jupiter.api.Tag;

import javax.sql.DataSource;
import java.sql.SQLException;

@Tag("mysql")
class DeliveryStorageMySqlTest extends DeliveryStorageContract {
    @Override
    DataSource newDatabase() throws SQLException {
        return MySqlTestDatabase.newDatabase();
    }
}
