package kr.shkworld.shktown.persistence.shop;

import kr.shkworld.shktown.testsupport.MySqlTestDatabase;
import org.junit.jupiter.api.Tag;

import javax.sql.DataSource;
import java.sql.SQLException;

@Tag("mysql")
class CityHallStockMySqlTest extends ShopStockContract {
    @Override
    DataSource newDatabase() throws SQLException {
        return MySqlTestDatabase.newDatabase();
    }

    @Override
    AgencyStockStorage newStock() {
        return AgencyStockStorage.cityHall();
    }

    @Override
    String account() {
        return "cityhall";
    }

    @Override
    String refPrefix() {
        return kr.shkworld.shktown.service.shop.ShopPurchases.CITYHALL_REF_PREFIX;
    }

    @Override
    String taxi() {
        return "shktown:cityhall_taxi_ticket";
    }

    @Override
    String uniform() {
        return "shktown:cityhall_uniform_head";
    }
}
