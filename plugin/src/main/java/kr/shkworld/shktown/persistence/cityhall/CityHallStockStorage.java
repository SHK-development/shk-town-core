package kr.shkworld.shktown.persistence.cityhall;

import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 시청 창고 재고 (CITYHALL-REQ-014·019). 아이템 ID별 수량만 센다: 주문한 물품은 국고에서 값을 치르는 순간 여기로 들어오고,
 * 근무 중인 직원이 꺼내 간다. 실제 아이템을 칸에 두지 않으므로 상자·호퍼·다른 사람의 인벤토리로 샐 길이 없다.
 * 수량은 0 미만이 될 수 없다 (꺼내기는 조건부 UPDATE, 테이블 CHECK 제약이 마지막 방어선). commit/rollback은 호출자가 한다.
 */
public final class CityHallStockStorage {
    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, List.of("/db/cityhall_stock.sql"));
    }

    /** 아이템별 재고 (재고가 있었던 아이템만). */
    public Map<String, Long> all(Connection connection) throws SQLException {
        var stock = new LinkedHashMap<String, Long>();
        try (var statement = connection.prepareStatement("SELECT item_id, quantity FROM cityhall_stock ORDER BY item_id");
             var rows = statement.executeQuery()) {
            while (rows.next()) {
                stock.put(rows.getString(1), rows.getLong(2));
            }
        }
        return stock;
    }

    public long quantity(Connection connection, String itemId) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT quantity FROM cityhall_stock WHERE item_id = ?")) {
            statement.setString(1, itemId);
            try (var rows = statement.executeQuery()) {
                return rows.next() ? rows.getLong(1) : 0;
            }
        }
    }

    /** 재고를 늘린다 (주문 입고, 꺼내기 실패 복구). */
    public void add(Connection connection, String itemId, long quantity, long now) throws SQLException {
        if (quantity < 1) {
            throw new IllegalArgumentException("수량은 1 이상이어야 합니다: " + quantity);
        }
        try (var statement = connection.prepareStatement("INSERT INTO cityhall_stock (item_id, quantity, updated_at)"
                + " VALUES (?, ?, ?) ON DUPLICATE KEY UPDATE quantity = quantity + VALUES(quantity),"
                + " updated_at = VALUES(updated_at)")) {
            statement.setString(1, itemId);
            statement.setLong(2, quantity);
            statement.setLong(3, now);
            statement.executeUpdate();
        }
    }

    /** 재고를 줄인다. 모자라면 아무것도 바꾸지 않고 false (동시에 꺼내도 합이 재고를 넘지 않는다). */
    public boolean take(Connection connection, String itemId, long quantity, long now) throws SQLException {
        if (quantity < 1) {
            throw new IllegalArgumentException("수량은 1 이상이어야 합니다: " + quantity);
        }
        try (var statement = connection.prepareStatement("UPDATE cityhall_stock SET quantity = quantity - ?,"
                + " updated_at = ? WHERE item_id = ? AND quantity >= ?")) {
            statement.setLong(1, quantity);
            statement.setLong(2, now);
            statement.setString(3, itemId);
            statement.setLong(4, quantity);
            return statement.executeUpdate() == 1;
        }
    }
}
