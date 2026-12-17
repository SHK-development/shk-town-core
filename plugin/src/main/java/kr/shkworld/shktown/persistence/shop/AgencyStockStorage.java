package kr.shkworld.shktown.persistence.shop;

import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 기관 창고 재고 (시청 CITYHALL-REQ-014·019, 119 MEDICAL-REQ-013). 아이템 ID별 수량만 센다: 주문한 물품은 공금에서 값을 치르는
 * 순간 여기로 들어오고, 근무 중인 직원이 꺼내 간다 (119는 되돌려 넣을 수도 있다). 실제 아이템을 칸에 두지 않으므로 상자·호퍼·
 * 다른 사람의 인벤토리로 샐 길이 없다. 수량은 0 미만이 될 수 없다 (꺼내기는 조건부 UPDATE, 테이블 CHECK 제약이 마지막 방어선).
 * commit/rollback은 호출자가 한다.
 *
 * <p>기관마다 테이블이 따로다 ({@code cityhall_stock}, {@code medical_stock}: 같은 모양). 하나의 테이블로 합치고 기관 열을
 * 붙이면 이미 배포된 시청 재고를 옮겨야 하지만, 테이블을 나누면 기존 데이터를 건드리지 않고 기관마다 재고가 섞이지 않는다.
 */
public final class AgencyStockStorage {
    /** 시청 창고 (기존 테이블 그대로). */
    public static AgencyStockStorage cityHall() {
        return new AgencyStockStorage("cityhall_stock", "/db/cityhall_stock.sql");
    }

    /** 119 창고. */
    public static AgencyStockStorage medical() {
        return new AgencyStockStorage("medical_stock", "/db/medical_stock.sql");
    }

    private final String table;
    private final String schemaResource;
    private final String selectAll;
    private final String selectOne;
    private final String insert;
    private final String decrement;

    /** @param table 테이블 이름 (SQL에 붙으므로 소문자·밑줄만 받는다. 사용자 입력이 아니라 위의 고정 값만 쓴다) */
    AgencyStockStorage(String table, String schemaResource) {
        if (!table.matches("[a-z_]+")) {
            throw new IllegalArgumentException("테이블 이름이 올바르지 않습니다: " + table);
        }
        this.table = table;
        this.schemaResource = schemaResource;
        this.selectAll = "SELECT item_id, quantity FROM " + table + " ORDER BY item_id";
        this.selectOne = "SELECT quantity FROM " + table + " WHERE item_id = ?";
        this.insert = "INSERT INTO " + table + " (item_id, quantity, updated_at) VALUES (?, ?, ?)"
                + " ON DUPLICATE KEY UPDATE quantity = quantity + VALUES(quantity), updated_at = VALUES(updated_at)";
        this.decrement = "UPDATE " + table + " SET quantity = quantity - ?, updated_at = ? WHERE item_id = ?"
                + " AND quantity >= ?";
    }

    public String table() {
        return table;
    }

    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, List.of(schemaResource));
    }

    /** 아이템별 재고 (재고가 있었던 아이템만). */
    public Map<String, Long> all(Connection connection) throws SQLException {
        var stock = new LinkedHashMap<String, Long>();
        try (var statement = connection.prepareStatement(selectAll);
             var rows = statement.executeQuery()) {
            while (rows.next()) {
                stock.put(rows.getString(1), rows.getLong(2));
            }
        }
        return stock;
    }

    public long quantity(Connection connection, String itemId) throws SQLException {
        try (var statement = connection.prepareStatement(selectOne)) {
            statement.setString(1, itemId);
            try (var rows = statement.executeQuery()) {
                return rows.next() ? rows.getLong(1) : 0;
            }
        }
    }

    /** 재고를 늘린다 (주문 입고, 꺼내기 실패 복구, 119 반환). */
    public void add(Connection connection, String itemId, long quantity, long now) throws SQLException {
        if (quantity < 1) {
            throw new IllegalArgumentException("수량은 1 이상이어야 합니다: " + quantity);
        }
        try (var statement = connection.prepareStatement(insert)) {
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
        try (var statement = connection.prepareStatement(decrement)) {
            statement.setLong(1, quantity);
            statement.setLong(2, now);
            statement.setString(3, itemId);
            statement.setLong(4, quantity);
            return statement.executeUpdate() == 1;
        }
    }
}
