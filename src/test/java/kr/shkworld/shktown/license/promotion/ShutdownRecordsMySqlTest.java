package kr.shkworld.shktown.license.promotion;

import kr.shkworld.shktown.platform.db.MySqlTestDatabase;
import org.junit.jupiter.api.Tag;

import javax.sql.DataSource;
import java.sql.SQLException;

@Tag("mysql")
class ShutdownRecordsMySqlTest extends ShutdownRecordsContract {
    @Override
    DataSource newDatabase() throws SQLException {
        return MySqlTestDatabase.newDatabase();
    }
}