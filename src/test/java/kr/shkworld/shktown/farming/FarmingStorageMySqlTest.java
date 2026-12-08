package kr.shkworld.shktown.farming;

import kr.shkworld.shktown.platform.db.MySqlTestDatabase;
import org.junit.jupiter.api.Tag;

import javax.sql.DataSource;
import java.sql.SQLException;

@Tag("mysql")
class FarmingStorageMySqlTest extends FarmingStorageContract {
    @Override
    DataSource newDatabase() throws SQLException {
        return MySqlTestDatabase.newDatabase();
    }
}
