package kr.shkworld.shktown.persistence.market;

import kr.shkworld.shktown.core.market.PriceSeries.Sample;
import kr.shkworld.shktown.persistence.market.PriceHistoryStorage.Row;
import kr.shkworld.shktown.testsupport.MySqlTestDatabase;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@Tag("mysql")
class PriceHistoryStorageMySqlTest {
    private static Row row(String product, long time, String price, long stock) {
        var value = price == null ? null : new BigDecimal(price);
        return new Row("shk_farming", product, new Sample(time, value, value, stock));
    }

    @Test
    void savesLoadsAndPurgesHistory() throws SQLException, IOException {
        var storage = new PriceHistoryStorage(MySqlTestDatabase.newDatabase());
        storage.initialize();
        storage.initialize();
        storage.insert(List.of(row("A", 2000, "227.00", 5000), row("B", 1000, null, 0)));

        assertEquals(List.of(row("B", 1000, null, 0), row("A", 2000, "227.00", 5000)), storage.load(0));
        assertEquals(1, storage.deleteBefore(2000));
        assertEquals(List.of(row("A", 2000, "227.00", 5000)), storage.load(0));
    }

    @Test
    void failedBatchLeavesNothingBehind() throws SQLException, IOException {
        var storage = new PriceHistoryStorage(MySqlTestDatabase.newDatabase());
        storage.initialize();
        storage.insert(List.of(row("A", 1000, "10.00", 1)));

        assertThrows(SQLException.class, () -> storage.insert(
                List.of(row("B", 1000, "10.00", 1), row("A", 1000, "11.00", 2))));

        assertEquals(List.of(row("A", 1000, "10.00", 1)), storage.load(0));
    }
}
