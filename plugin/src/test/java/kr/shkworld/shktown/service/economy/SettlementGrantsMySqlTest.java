package kr.shkworld.shktown.service.economy;

import kr.shkworld.shktown.testsupport.MySqlTestDatabase;
import org.junit.jupiter.api.Tag;

import javax.sql.DataSource;
import java.sql.SQLException;

@Tag("mysql")
class SettlementGrantsMySqlTest extends SettlementGrantsContract {
    @Override
    DataSource newDatabase() throws SQLException {
        return MySqlTestDatabase.newDatabase();
    }
}
