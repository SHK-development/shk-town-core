package kr.shkworld.shktown.persistence.shop;

import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 기관 창고 재고 (시청 CITYHALL-REQ-014·019, 119 MEDICAL-REQ-013). 아이템 ID별 수량만 센다: 주문한 물품은 공금에서 값을 치르는
 * 순간 여기로 들어오고, 근무 중인 직원이 꺼내 간다 (119는 되돌려 넣을 수도 있다). 실제 아이템을 칸에 두지 않으므로 상자·호퍼·
 * 다른 사람의 인벤토리로 샐 길이 없다. 수량은 0 미만이 될 수 없다 (꺼내기는 조건부 UPDATE, 테이블 CHECK 제약이 마지막 방어선).
 * commit/rollback은 호출자가 한다.
 *
 * <p><b>닳은 물품</b> (개발자 결정 ⑨, 2026-12-18): 직원이 쓰다 돌려넣은 내구도 장비(제복·AED 등)는 내구도·수리로 늘어난 최대
 * 내구도·누적 수리 횟수가 아이템마다 다르므로 개수로 셀 수 없다. 그런 물품은 아이템째 직렬화해 {@code <테이블>_worn}에 한 줄씩
 * 두고, 꺼낼 때 같은 상태로 돌려준다. 새 물품은 지금처럼 수량만 센다. 화면의 재고는 둘의 합이다 ({@link #totals}).
 *
 * <p>기관마다 테이블이 따로다 ({@code cityhall_stock}, {@code medical_stock}: 같은 모양). 하나의 테이블로 합치고 기관 열을
 * 붙이면 이미 배포된 시청 재고를 옮겨야 하지만, 테이블을 나누면 기존 데이터를 건드리지 않고 기관마다 재고가 섞이지 않는다.
 */
public final class AgencyStockStorage {
    /** 시청 창고 (기존 테이블 그대로). */
    public static AgencyStockStorage cityHall() {
        return new AgencyStockStorage("cityhall_stock", "/db/cityhall_stock.sql", "/db/cityhall_stock_worn.sql");
    }

    /** 119 창고. */
    public static AgencyStockStorage medical() {
        return new AgencyStockStorage("medical_stock", "/db/medical_stock.sql", "/db/medical_stock_worn.sql");
    }

    private final String table;
    private final List<String> schemaResources;
    private final String selectAll;
    private final String selectOne;
    private final String insert;
    private final String decrement;
    private final String wornInsert;
    private final String wornSelect;
    private final String wornDelete;
    private final String wornCounts;
    static final String QUARANTINE_PREFIX = "unreadable:";
    private static final int ITEM_ID_MAX = 64; // *_stock_worn.item_id VARCHAR(64)

    /** @param table 테이블 이름 (SQL에 붙으므로 소문자·밑줄만 받는다. 사용자 입력이 아니라 위의 고정 값만 쓴다) */
    AgencyStockStorage(String table, String schemaResource, String wornSchemaResource) {
        if (!table.matches("[a-z_]+")) {
            throw new IllegalArgumentException("테이블 이름이 올바르지 않습니다: " + table);
        }
        this.table = table;
        this.schemaResources = List.of(schemaResource, wornSchemaResource);
        this.selectAll = "SELECT item_id, quantity FROM " + table + " ORDER BY item_id";
        this.selectOne = "SELECT quantity FROM " + table + " WHERE item_id = ?";
        this.insert = "INSERT INTO " + table + " (item_id, quantity, updated_at) VALUES (?, ?, ?)"
                + " ON DUPLICATE KEY UPDATE quantity = quantity + VALUES(quantity), updated_at = VALUES(updated_at)";
        this.decrement = "UPDATE " + table + " SET quantity = quantity - ?, updated_at = ? WHERE item_id = ?"
                + " AND quantity >= ?";
        var worn = table + "_worn";
        this.wornInsert = "INSERT INTO " + worn + " (item_id, item_data, created_at) VALUES (?, ?, ?)";
        this.wornSelect = "SELECT worn_id, item_data FROM " + worn + " WHERE item_id = ? ORDER BY worn_id LIMIT ? FOR UPDATE";
        this.wornDelete = "DELETE FROM " + worn + " WHERE worn_id = ?";
        this.wornCounts = "SELECT item_id, COUNT(*) FROM " + worn + " GROUP BY item_id";
    }

    public String table() {
        return table;
    }

    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, schemaResources);
    }

    /** 아이템별 새 물품 재고 (재고가 있었던 아이템만). 닳은 물품은 들어 있지 않다: 화면에는 {@link #totals}를 쓴다. */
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

    /** 새 물품 수량을 읽고 그 줄을 트랜잭션이 끝날 때까지 잠근다 (꺼내기: 읽은 만큼 줄이는 사이에 다른 꺼내기가 끼지 않게). */
    public long lockQuantity(Connection connection, String itemId) throws SQLException {
        try (var statement = connection.prepareStatement(selectOne + " FOR UPDATE")) {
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

    /** 아이템별 전체 재고: 새 물품 수량과 닳은 물품 개수의 합. 격리한 행({@link #quarantineId})은 세지 않는다. */
    public Map<String, Long> totals(Connection connection) throws SQLException {
        var totals = all(connection);
        try (var statement = connection.prepareStatement(wornCounts);
             var rows = statement.executeQuery()) {
            while (rows.next()) {
                var itemId = rows.getString(1);
                if (!itemId.startsWith(QUARANTINE_PREFIX)) {
                    totals.merge(itemId, rows.getLong(2), Long::sum);
                }
            }
        }
        return totals;
    }

    /**
     * 읽지 못한(역직렬화 실패) 닳은 물품을 격리해 둘 item_id. 원래 품목에서 빼서 그 품목 꺼내기가 계속 막히지 않게 하고,
     * 바이트는 지우지 않고 남겨 관리자가 DB에서 확인·복구할 수 있게 한다. 화면 재고와 꺼내기에는 나오지 않는다.
     */
    public static String quarantineId(String itemId) {
        var id = QUARANTINE_PREFIX + itemId;
        return id.length() <= ITEM_ID_MAX ? id : id.substring(0, ITEM_ID_MAX);
    }

    /** 한 아이템의 전체 재고 (새 물품 + 닳은 물품). */
    public long total(Connection connection, String itemId) throws SQLException {
        return totals(connection).getOrDefault(itemId, 0L);
    }

    /** 닳은 물품 한 개를 저장한다. {@code item}은 그 물품 하나를 직렬화한 바이트다 (반환, 지급 실패 복구). */
    public void addWorn(Connection connection, String itemId, byte[] item, long now) throws SQLException {
        if (item == null || item.length == 0) {
            throw new IllegalArgumentException("닳은 물품의 데이터가 비어 있습니다: " + itemId);
        }
        try (var statement = connection.prepareStatement(wornInsert)) {
            statement.setString(1, itemId);
            statement.setBytes(2, item);
            statement.setLong(3, now);
            statement.executeUpdate();
        }
    }

    /**
     * 닳은 물품을 먼저 들어온 것부터 최대 {@code limit}개 꺼낸다(지운다). 실제로 지운 줄만 돌려주므로 동시에 꺼내도 같은 물품이 두 번
     * 나가지 않는다. 지급하지 못하면 호출자가 {@link #addWorn}으로 되돌린다.
     */
    public List<byte[]> takeWorn(Connection connection, String itemId, int limit) throws SQLException {
        if (limit < 1) {
            throw new IllegalArgumentException("수량은 1 이상이어야 합니다: " + limit);
        }
        var found = new LinkedHashMap<Long, byte[]>();
        try (var statement = connection.prepareStatement(wornSelect)) {
            statement.setString(1, itemId);
            statement.setInt(2, limit);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    found.put(rows.getLong(1), rows.getBytes(2));
                }
            }
        }
        var taken = new ArrayList<byte[]>();
        try (var statement = connection.prepareStatement(wornDelete)) {
            for (var row : found.entrySet()) {
                statement.setLong(1, row.getKey());
                if (statement.executeUpdate() == 1) {
                    taken.add(row.getValue());
                }
            }
        }
        return taken;
    }
}
