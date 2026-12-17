package kr.shkworld.shktown.persistence.shop;

import kr.shkworld.shktown.testsupport.MySqlTestDatabase;
import org.junit.jupiter.api.Tag;

import javax.sql.DataSource;
import java.sql.SQLException;

@Tag("mysql")
class MedicalStockMySqlTest extends ShopStockContract {
    @Override
    DataSource newDatabase() throws SQLException {
        return MySqlTestDatabase.newDatabase();
    }

    @Override
    AgencyStockStorage newStock() {
        return AgencyStockStorage.medical();
    }

    @Override
    String account() {
        return "medical";
    }

    @Override
    String refPrefix() {
        return kr.shkworld.shktown.service.shop.ShopPurchases.MEDICAL_REF_PREFIX;
    }

    @Override
    String taxi() {
        return "shktown:civil_aed";
    }

    @Override
    String uniform() {
        return "shktown:medical_uniform_male_head";
    }
}
