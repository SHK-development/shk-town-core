package kr.shkworld.shktown.persistence.shop;

import org.h2.jdbcx.JdbcDataSource;

import javax.sql.DataSource;
import java.util.UUID;

class CityHallStockH2Test extends ShopStockContract {
    @Override
    DataSource newDatabase() {
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        return db;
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
