package kr.shkworld.shktown.persistence.pawn;

import kr.shkworld.shktown.testsupport.MySqlTestDatabase;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 뒷거래(현금다발 교환) 기록은 재기동 뒤 복제품을 거절하는 유일한 근거다(QA P-1). 돈 경로라 실제 MySQL 8.4로 확인한다
 * (QA 권고, PM 채택 2026-12-21).
 */
@Tag("mysql")
class PawnExchangeStorageMySqlTest {

    @Test
    void exchangesSurviveRestartAndASecondRecordOfTheSameBundleIsRefused() throws Exception {
        var db = MySqlTestDatabase.newDatabase();
        var storage = new PawnExchangeStorage();
        storage.initialize(db);
        storage.initialize(db); // 기동마다 다시 불린다: 이미 있는 표에서도 실패하지 않는다
        String first = UUID.randomUUID().toString();
        String second = UUID.randomUUID().toString();
        UUID player = UUID.randomUUID();

        try (var c = db.getConnection()) {
            assertTrue(storage.record(c, first, player, "theft_vinyl_bag", 100_000L, 80_000L, 1_000L));
            assertFalse(storage.record(c, first, UUID.randomUUID(), "theft_vinyl_bag", 100_000L, 80_000L, 2_000L),
                    "같은 다발 ID(복제품)는 두 번 기록되지 않는다");
            assertTrue(storage.record(c, second, player, "theft_small_goods", 9_000_000_000L, 7_200_000_000L, 3_000L),
                    "int 범위를 넘는 금액");
        }

        var restarted = new PawnExchangeStorage(); // 재기동: 새 인스턴스가 DB에서 다시 읽는다
        restarted.initialize(db);
        try (var c = db.getConnection()) {
            assertEquals(Set.of(first, second), restarted.all(c), "UUID 36자가 잘리지 않고 그대로 돌아온다");
            try (var query = c.prepareStatement(
                    "SELECT player_uuid, paid, exchanged_at FROM pawn_bundle_exchanges WHERE bundle_id = ?")) {
                query.setString(1, first);
                try (var row = query.executeQuery()) {
                    assertTrue(row.next());
                    assertEquals(player.toString(), row.getString(1), "복제품 시도가 첫 기록을 덮지 않는다");
                    assertEquals(80_000L, row.getLong(2));
                    assertEquals(1_000L, row.getLong(3));
                }
                query.setString(1, second);
                try (var row = query.executeQuery()) {
                    assertTrue(row.next());
                    assertEquals(7_200_000_000L, row.getLong(2));
                }
            }
        }
    }
}
