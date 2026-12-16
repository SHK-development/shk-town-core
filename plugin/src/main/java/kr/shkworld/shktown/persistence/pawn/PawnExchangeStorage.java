package kr.shkworld.shktown.persistence.pawn;

import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 교환한 현금다발 고유 ID 기록 (QA P-1). 지급은 발행(MeowEco)이라 Core DB와 한 트랜잭션으로 묶을 수 없다. 그래서 교환이 끝난 뒤
 * 기록하고, 기동 때 전부 읽어 복제품을 거절한다. 기록 전에 크래시가 나도 아이템은 이미 회수되었으므로 손실은 없고,
 * 남는 위험은 그 짧은 사이에 같은 ID의 복제품을 교환하는 것뿐이다.
 */
public final class PawnExchangeStorage {
    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, List.of("/db/pawn_bundle_exchanges.sql"));
    }

    public Set<String> all(Connection c) throws SQLException {
        var ids = new HashSet<String>();
        try (var statement = c.prepareStatement("SELECT bundle_id FROM pawn_bundle_exchanges");
             var rows = statement.executeQuery()) {
            while (rows.next()) {
                ids.add(rows.getString(1));
            }
        }
        return ids;
    }

    /** 이미 있으면 false (복제품 교환이 기록 사이를 빠져나간 경우, 호출자가 경고한다). */
    public boolean record(Connection c, String bundleId, UUID player, String item, long principal, long paid, long at)
            throws SQLException {
        try (var insert = c.prepareStatement("INSERT IGNORE INTO pawn_bundle_exchanges "
                + "(bundle_id, player_uuid, item_id, principal, paid, exchanged_at) VALUES (?, ?, ?, ?, ?, ?)")) {
            insert.setString(1, bundleId);
            insert.setString(2, player.toString());
            insert.setString(3, item);
            insert.setLong(4, principal);
            insert.setLong(5, paid);
            insert.setLong(6, at);
            return insert.executeUpdate() == 1;
        }
    }
}
