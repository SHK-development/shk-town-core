package kr.shkworld.shktown.persistence.market;

import kr.shkworld.shktown.core.market.PriceSeries.Sample;
import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** 상점 시세 이력 저장. 모든 호출은 비동기 스레드에서 한다. */
public final class PriceHistoryStorage {
    public record Row(String shopId, String productId, Sample sample) {}

    private final DataSource database;

    public PriceHistoryStorage(DataSource database) {
        this.database = database;
    }

    public void initialize() throws IOException, SQLException {
        SqlSchema.run(database, List.of("/db/shop_price_history.sql"));
    }

    /** 같은 상품·시각의 행이 이미 있으면 전체를 넣지 않는다. */
    public void insert(List<Row> rows) throws SQLException {
        try (var connection = database.getConnection()) {
            connection.setAutoCommit(false);
            try (var statement = connection.prepareStatement("""
                    INSERT INTO shop_price_history (shop_id, product_id, buy_price, sell_price, stock, recorded_at)
                    VALUES (?, ?, ?, ?, ?, ?)""")) {
                for (var row : rows) {
                    statement.setString(1, row.shopId());
                    statement.setString(2, row.productId());
                    statement.setBigDecimal(3, row.sample().buy());
                    statement.setBigDecimal(4, row.sample().sell());
                    statement.setLong(5, row.sample().stock());
                    statement.setLong(6, row.sample().time());
                    statement.addBatch();
                }
                statement.executeBatch();
                connection.commit();
            } catch (SQLException | RuntimeException e) {
                connection.rollback();
                throw e;
            } finally {
                connection.setAutoCommit(true);
            }
        }
    }

    /** {@code since} 이후의 행을 시간 순서로 읽는다. */
    public List<Row> load(long since) throws SQLException {
        try (var connection = database.getConnection(); var statement = connection.prepareStatement("""
                SELECT shop_id, product_id, buy_price, sell_price, stock, recorded_at FROM shop_price_history
                WHERE recorded_at >= ? ORDER BY recorded_at""")) {
            statement.setLong(1, since);
            try (var result = statement.executeQuery()) {
                var rows = new ArrayList<Row>();
                while (result.next()) {
                    rows.add(new Row(result.getString(1), result.getString(2), new Sample(result.getLong(6),
                            result.getBigDecimal(3), result.getBigDecimal(4), result.getLong(5))));
                }
                return rows;
            }
        }
    }

    public int deleteBefore(long cutoff) throws SQLException {
        try (var connection = database.getConnection();
             var statement = connection.prepareStatement("DELETE FROM shop_price_history WHERE recorded_at < ?")) {
            statement.setLong(1, cutoff);
            return statement.executeUpdate();
        }
    }
}
