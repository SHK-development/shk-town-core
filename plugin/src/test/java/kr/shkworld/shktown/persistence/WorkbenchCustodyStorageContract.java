package kr.shkworld.shktown.persistence;

import kr.shkworld.shktown.persistence.storage.WorkbenchCustodyStorage;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 요리 조리대 투입물 기록의 저장·반환 확인 규칙 (H2와 실제 MySQL에서 같은 동작). */
abstract class WorkbenchCustodyStorageContract {
    abstract DataSource newDatabase() throws Exception;

    private static final byte[] ITEMS = {1, 2, 3};
    private static final byte[] NEWER_ITEMS = {9, 8};

    private record Fixture(DataSource db, WorkbenchCustodyStorage storage) {}

    private Fixture fixture() throws Exception {
        var db = newDatabase();
        var storage = new WorkbenchCustodyStorage();
        storage.initialize(db);
        return new Fixture(db, storage);
    }

    @Test
    void findsNothingWhenNeverSaved() throws Exception {
        var f = fixture();
        try (var c = f.db().getConnection()) {
            assertTrue(f.storage().find(c, UUID.randomUUID()).isEmpty());
        }
    }

    @Test
    void savedContentsAreFoundWithStationAndRevision() throws Exception {
        var f = fixture();
        var player = UUID.randomUUID();
        try (var c = f.db().getConnection()) {
            assertTrue(f.storage().save(c, player, "workbench:oven", ITEMS, 100));

            var found = f.storage().find(c, player).orElseThrow();
            assertEquals("workbench:oven", found.stationId());
            assertArrayEquals(ITEMS, found.contents());
            assertEquals(100, found.revision());
            assertTrue(f.storage().find(c, UUID.randomUUID()).isEmpty());
        }
    }

    @Test
    void emptyContentsLeaveNothingToReturn() throws Exception {
        var f = fixture();
        var player = UUID.randomUUID();
        try (var c = f.db().getConnection()) {
            f.storage().save(c, player, "workbench:oven", ITEMS, 100);
            assertTrue(f.storage().save(c, player, "workbench:oven", null, 101));

            assertTrue(f.storage().find(c, player).isEmpty());
        }
    }

    @Test
    void olderRevisionDoesNotOverwriteNewer() throws Exception {
        var f = fixture();
        var player = UUID.randomUUID();
        try (var c = f.db().getConnection()) {
            f.storage().save(c, player, "workbench:pan", NEWER_ITEMS, 200);

            assertFalse(f.storage().save(c, player, "workbench:oven", ITEMS, 100));
            assertFalse(f.storage().save(c, player, "workbench:oven", null, 200)); // 같은 값도 덮지 않는다

            var found = f.storage().find(c, player).orElseThrow();
            assertEquals("workbench:pan", found.stationId());
            assertArrayEquals(NEWER_ITEMS, found.contents());
            assertEquals(200, found.revision());
        }
    }

    @Test
    void claimOnlyWithMatchingRevisionAndOnlyOnce() throws Exception {
        var f = fixture();
        var player = UUID.randomUUID();
        try (var c = f.db().getConnection()) {
            f.storage().save(c, player, "workbench:oven", ITEMS, 100);

            assertFalse(f.storage().claim(c, player, 99)); // 읽은 뒤 바뀐 기록은 비우지 않는다
            assertTrue(f.storage().find(c, player).isPresent());

            assertTrue(f.storage().claim(c, player, 100));
            assertFalse(f.storage().claim(c, player, 100)); // 두 번째 호출자는 돌려주지 않는다
            assertTrue(f.storage().find(c, player).isEmpty());
        }
    }

    @Test
    void claimOfUnknownPlayerDoesNothing() throws Exception {
        var f = fixture();
        try (var c = f.db().getConnection()) {
            assertFalse(f.storage().claim(c, UUID.randomUUID(), 1));
        }
    }

    @Test
    void saveAfterClaimWorksWithNewerRevision() throws Exception {
        var f = fixture();
        var player = UUID.randomUUID();
        try (var c = f.db().getConnection()) {
            f.storage().save(c, player, "workbench:oven", ITEMS, 100);
            f.storage().claim(c, player, 100);

            assertTrue(f.storage().save(c, player, "workbench:stove", NEWER_ITEMS, 101));
            var found = f.storage().find(c, player).orElseThrow();
            assertEquals("workbench:stove", found.stationId());
            assertArrayEquals(NEWER_ITEMS, found.contents());
        }
    }

    @Test
    void restartKeepsContents() throws Exception {
        var f = fixture();
        var player = UUID.randomUUID();
        try (var c = f.db().getConnection()) {
            f.storage().save(c, player, "workbench:oven", ITEMS, 100);
        }

        var restarted = new WorkbenchCustodyStorage();
        restarted.initialize(f.db());
        try (var c = f.db().getConnection()) {
            assertArrayEquals(ITEMS, restarted.find(c, player).orElseThrow().contents());
        }
    }
}
