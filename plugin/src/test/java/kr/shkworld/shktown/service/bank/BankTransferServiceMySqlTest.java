package kr.shkworld.shktown.service.bank;

import kr.shkworld.shktown.testsupport.MySqlTestDatabase;
import org.junit.jupiter.api.Tag;

import javax.sql.DataSource;
import java.sql.SQLException;

/** 실제 MySQL 8.4에서 같은 약속과 동시성(진행 중 중복 키, 장부상 잔액 잠금)을 확인한다. */
@Tag("mysql")
class BankTransferServiceMySqlTest extends BankTransferServiceContract {
    @Override
    DataSource newDatabase() throws SQLException {
        return MySqlTestDatabase.newDatabase();
    }
}
