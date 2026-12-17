package kr.shkworld.shktown.service.credit;

import kr.shkworld.shktown.testsupport.MySqlTestDatabase;
import org.junit.jupiter.api.Tag;

import javax.sql.DataSource;

/** 크레딧 상점 구매(CD 차감·선물함·도전권·중복 확인)를 실제 MySQL 8.4에서 확인한다. */
@Tag("mysql")
class CreditShopMySqlTest extends CreditShopTest {
    @Override
    DataSource newDatabase() throws Exception {
        return MySqlTestDatabase.newDatabase();
    }
}
