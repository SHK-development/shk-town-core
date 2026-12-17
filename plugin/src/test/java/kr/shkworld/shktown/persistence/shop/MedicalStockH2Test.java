package kr.shkworld.shktown.persistence.shop;

import org.h2.jdbcx.JdbcDataSource;

import javax.sql.DataSource;
import java.util.UUID;

/** 119 창고(medical_stock)도 시청 창고와 같은 계약을 지킨다 (MEDICAL-REQ-013). */
class MedicalStockH2Test extends ShopStockContract {
    @Override
    DataSource newDatabase() {
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        return db;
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
