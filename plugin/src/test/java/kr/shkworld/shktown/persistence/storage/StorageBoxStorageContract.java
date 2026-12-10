package kr.shkworld.shktown.persistence.storage;

import kr.shkworld.shktown.core.credit.CreditTypes.Kind;
import kr.shkworld.shktown.core.storage.StoragePrices;
import kr.shkworld.shktown.core.storage.StorageSite;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.credit.CreditStorage;
import kr.shkworld.shktown.service.storage.StorageExpansion;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 창고의 약속: 열은 결제한 만큼만 늘고, 이전 저장이 새 내용을 덮지 않으며, 장소·플레이어끼리 섞이지 않는다. */
abstract class StorageBoxStorageContract {
    abstract DataSource newDatabase() throws Exception;

    private final StorageBoxStorage boxes = new StorageBoxStorage();
    private final CreditStorage credits = new CreditStorage();
    private final UUID player = UUID.randomUUID();
    private DataSource db;
    private StorageExpansion expansion;

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
        boxes.initialize(db);
        credits.initialize(db);
        expansion = new StorageExpansion(db, credits, boxes,
                new StoragePrices(BigDecimal.valueOf(30_000), List.of(1_200L, 1_700L, 2_200L, 2_700L, 3_200L)));
    }

    private boolean addRow(StorageSite site, int expected) throws Exception {
        return JdbcTransaction.run(db, c -> boxes.addRow(c, player, site, expected));
    }

    private int rows(StorageSite site) throws Exception {
        try (var c = db.getConnection()) {
            return boxes.find(c, player, site).map(StorageBoxStorage.Box::rows).orElse(0);
        }
    }

    private long credit() throws Exception {
        try (var c = db.getConnection()) {
            return credits.balance(c, player);
        }
    }

    private void grant(long amount) throws Exception {
        JdbcTransaction.run(db, c -> credits.grant(c, player, amount, Kind.GRANT, null, "test", null, 0));
    }

    @Test
    void unlockIsPerSiteAndOnlyOnce() throws Exception {
        assertTrue(addRow(StorageSite.PLAZA, 0));

        assertFalse(addRow(StorageSite.PLAZA, 0));
        assertEquals(1, rows(StorageSite.PLAZA));
        assertEquals(0, rows(StorageSite.MINE));
    }

    @Test
    void olderSaveNeverOverwritesNewerContents() throws Exception {
        addRow(StorageSite.PLAZA, 0);
        try (var c = db.getConnection()) {
            assertTrue(boxes.save(c, player, StorageSite.PLAZA, new byte[]{2}, 2));
            assertFalse(boxes.save(c, player, StorageSite.PLAZA, new byte[]{1}, 1));

            assertArrayEquals(new byte[]{2}, boxes.find(c, player, StorageSite.PLAZA).orElseThrow().contents());
        }
    }

    @Test
    void expansionChargesAndAddsOneRowUpToSix() throws Exception {
        addRow(StorageSite.PLAZA, 0);
        grant(11_000);

        for (int current = 1; current < 6; current++) {
            assertEquals(StorageExpansion.Result.EXPANDED, expansion.buy(player, StorageSite.PLAZA, current));
        }

        assertEquals(6, rows(StorageSite.PLAZA));
        assertEquals(0, credit());
    }

    @Test
    void insufficientCreditChangesNothing() throws Exception {
        addRow(StorageSite.PLAZA, 0);
        grant(1_199);

        assertEquals(StorageExpansion.Result.INSUFFICIENT, expansion.buy(player, StorageSite.PLAZA, 1));

        assertEquals(1, rows(StorageSite.PLAZA));
        assertEquals(1_199, credit());
    }

    @Test
    void staleOrRepeatedExpansionDoesNotCharge() throws Exception {
        addRow(StorageSite.PLAZA, 0);
        grant(10_000);
        expansion.buy(player, StorageSite.PLAZA, 1);

        assertEquals(StorageExpansion.Result.CHANGED, expansion.buy(player, StorageSite.PLAZA, 1));
        // 열 수가 맞지 않는 요청도 차감까지 롤백된다.
        assertEquals(StorageExpansion.Result.CHANGED, expansion.buy(player, StorageSite.PLAZA, 4));

        assertEquals(10_000 - 1_200, credit());
        assertEquals(2, rows(StorageSite.PLAZA));
    }
}
