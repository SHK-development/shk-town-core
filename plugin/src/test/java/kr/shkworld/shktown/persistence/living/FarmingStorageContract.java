package kr.shkworld.shktown.persistence.living;

import kr.shkworld.shktown.persistence.living.FarmingStorage.Claim;
import kr.shkworld.shktown.persistence.living.FarmingStorage.CropRecord;
import kr.shkworld.shktown.persistence.living.FarmingStorage.Pos;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.service.license.LifeLicenseGrant;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.persistence.license.LifeLicenseSchema;
import kr.shkworld.shktown.testsupport.SwitchableDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 농지 소유·재배 기록과 운영진 라이센스 지급 계약 (farming.md 4장). 동시 등록은 하나만 성공하고, 같은 작물은 한 번만
 * 보상하며, 실패하면 아무것도 바뀌지 않는다. H2와 MySQL 8.4에서 같은 테스트를 실행한다.
 */
abstract class FarmingStorageContract {
    SwitchableDataSource db;
    LifeLicenseRepository licenses = new LifeLicenseRepository();
    FarmingStorage storage = new FarmingStorage(licenses);
    LifeLicenseGrant grants = new LifeLicenseGrant(licenses);
    UUID player = UUID.randomUUID();

    abstract DataSource newDatabase() throws SQLException;

    @BeforeEach
    void setUpDatabase() throws Exception {
        db = new SwitchableDataSource(newDatabase());
        LifeLicenseSchema.initialize(db);
        storage.initialize(db);
    }

    LifeLicenseGrant.Result grant(UUID id) throws SQLException {
        try (var connection = db.getConnection()) {
            return grants.grant(connection, id, LicenseType.FARMING);
        }
    }

    Claim claim(String plot, UUID id, int slot, int grade) throws SQLException {
        try (var connection = db.getConnection()) {
            return storage.claim(connection, plot, id, slot, grade, 1L);
        }
    }

    Optional<LifeLicenseRepository.Progress> progress(UUID id) throws SQLException {
        try (var connection = db.getConnection()) {
            return licenses.findProgress(connection, id, LicenseType.FARMING);
        }
    }

    CropRecord crop(String plot, int x, long plantedAt) {
        return new CropRecord(new Pos("farm", x, 65, 10), plot, player, "soybean", plantedAt, false);
    }

    void plant(CropRecord record) throws SQLException {
        try (var connection = db.getConnection()) {
            storage.plant(connection, record);
        }
    }

    Optional<LifeLicenseRepository.Progress> harvest(CropRecord record) throws SQLException {
        try (var connection = db.getConnection()) {
            return storage.harvest(connection, record, 5).map(FarmingStorage.Harvest::progress);
        }
    }

    List<CropRecord> crops() throws SQLException {
        try (var connection = db.getConnection()) {
            return storage.crops(connection);
        }
    }

    // ---------- 라이센스 지급 (DEC-008) ----------

    @Test
    void grantGivesGradeNineOnceAndKeepsProgress() throws Exception {
        assertEquals(LifeLicenseGrant.Result.GRANTED, grant(player));
        assertEquals(new LifeLicenseRepository.Progress(9, 0), progress(player).orElseThrow());
        try (var connection = db.getConnection()) {
            connection.setAutoCommit(true);
            licenses.addExperience(connection, player, LicenseType.FARMING, 120);
        }
        assertEquals(LifeLicenseGrant.Result.ALREADY_OWNED, grant(player), "재지급");
        assertEquals(new LifeLicenseRepository.Progress(9, 120), progress(player).orElseThrow(), "진행도 유지");
        try (var connection = db.getConnection()) {
            assertThrows(IllegalArgumentException.class,
                    () -> grants.grant(connection, player, LicenseType.CRAFTING), "전문 라이센스는 대상 아님");
        }
    }

    // ---------- 농지 등록 (REQ-002) ----------

    @Test
    void claimChecksLicenseGradeOwnerAndSlot() throws Exception {
        assertEquals(Claim.NO_LICENSE, claim("A1", player, 1, 9));
        grant(player);
        assertEquals(Claim.LOW_GRADE, claim("A1", player, 2, 5), "둘째 농지는 5급");
        assertEquals(Claim.CLAIMED, claim("A1", player, 1, 9));
        assertEquals(Claim.SLOT_USED, claim("A2", player, 1, 9), "첫째 슬롯 중복");
        var other = UUID.randomUUID();
        grant(other);
        assertEquals(Claim.PLOT_TAKEN, claim("A1", other, 1, 9));
        assertEquals(Claim.CLAIMED, claim("A2", other, 1, 9));
        try (var connection = db.getConnection()) {
            var owners = storage.owners(connection);
            assertEquals(new FarmingStorage.Owner(player, 1), owners.get("A1"));
            assertEquals(new FarmingStorage.Owner(other, 1), owners.get("A2"));
        }
    }

    /** 경합: 여러 플레이어가 같은 밭을, 한 플레이어가 같은 슬롯으로 여러 밭을 동시에 등록해도 하나만 성공. */
    @Test
    void concurrentClaimsLeaveOneWinner() throws Exception {
        var players = new ArrayList<UUID>();
        for (int i = 0; i < 6; i++) {
            var id = UUID.randomUUID();
            grant(id);
            players.add(id);
        }
        grant(player);
        var tasks = new ArrayList<Callable<Claim>>();
        for (var id : players) {
            tasks.add(() -> claim("A1", id, 1, 9));
        }
        for (int i = 0; i < 6; i++) {
            String plot = "B" + i;
            tasks.add(() -> claim(plot, player, 1, 9));
        }
        var results = runTogether(tasks);
        assertEquals(1, results.subList(0, 6).stream().filter(r -> r == Claim.CLAIMED).count(), "같은 밭");
        assertTrue(results.subList(0, 6).stream().allMatch(r -> r == Claim.CLAIMED || r == Claim.PLOT_TAKEN));
        assertEquals(1, results.subList(6, 12).stream().filter(r -> r == Claim.CLAIMED).count(), "같은 슬롯");
        assertTrue(results.subList(6, 12).stream().allMatch(r -> r == Claim.CLAIMED || r == Claim.SLOT_USED));
        try (var connection = db.getConnection()) {
            assertEquals(2, storage.owners(connection).size());
        }
    }

    // ---------- 재배·수확 (REQ-005) ----------

    @Test
    void harvestRewardsOnlyOncePerPlanting() throws Exception {
        grant(player);
        var record = crop("A1", 10, 1000);
        plant(record);
        assertEquals(List.of(record), crops());
        assertEquals(new LifeLicenseRepository.Progress(9, 5), harvest(record).orElseThrow());
        assertTrue(harvest(record).isEmpty(), "같은 작물 두 번째 수확");
        assertEquals(5, progress(player).orElseThrow().experience());
        assertTrue(crops().isEmpty());
    }

    /** 다른 심기(심은 시각이 다름)의 기록으로는 수확할 수 없다: 되살아난 옛 작물 블록으로 보상을 받지 못한다. */
    @Test
    void harvestNeedsTheSamePlanting() throws Exception {
        grant(player);
        var first = crop("A1", 10, 1000);
        plant(first);
        var replanted = crop("A1", 10, 2000);
        plant(replanted);
        assertEquals(List.of(replanted), crops(), "같은 칸 재심기는 기록을 바꾼다");
        assertTrue(harvest(first).isEmpty());
        assertTrue(harvest(new CropRecord(replanted.pos(), "A1", UUID.randomUUID(), "soybean", 2000, false)).isEmpty(),
                "다른 플레이어");
        assertEquals(0, progress(player).orElseThrow().experience());
        assertTrue(harvest(replanted).isPresent());
    }

    /** 씨앗을 이미 돌려받은 작물은 재시작한 뒤에도 구분된다. */
    @Test
    void keptSeedIsRemembered() throws Exception {
        var kept = new CropRecord(new Pos("farm", 11, 65, 10), "A1", player, "soybean", 1000, true);
        plant(kept);
        assertEquals(List.of(kept), crops());
    }

    /** 경험치를 저장할 수 없으면(라이센스 없음) 기록도 지우지 않는다. */
    @Test
    void harvestWithoutLicenseChangesNothing() throws Exception {
        var record = crop("A1", 10, 1000);
        plant(record);
        assertTrue(harvest(record).isEmpty());
        assertEquals(List.of(record), crops());
    }

    @Test
    void concurrentHarvestRewardsOnce() throws Exception {
        grant(player);
        var record = crop("A1", 10, 1000);
        plant(record);
        var tasks = new ArrayList<Callable<Boolean>>();
        for (int i = 0; i < 8; i++) {
            tasks.add(() -> harvest(record).isPresent());
        }
        assertEquals(1, runTogether(tasks).stream().filter(Boolean::booleanValue).count());
        assertEquals(5, progress(player).orElseThrow().experience());
    }

    @Test
    void forgetRemovesOnlyThatPlanting() throws Exception {
        var record = crop("A1", 10, 1000);
        plant(record);
        try (var connection = db.getConnection()) {
            connection.setAutoCommit(true);
            storage.forget(connection, crop("A1", 10, 999));
            assertEquals(1, storage.crops(connection).size(), "심은 시각이 다르면 그대로");
            storage.forget(connection, record);
            assertTrue(storage.crops(connection).isEmpty());
        }
    }

    // ---------- 회수 (DEC-013) ----------

    @Test
    void revokeRemovesOwnerAndOnlyThatPlotsCrops() throws Exception {
        grant(player);
        claim("A1", player, 1, 9);
        var mine = crop("A1", 10, 1000);
        var elsewhere = crop("A2", 20, 1000);
        plant(mine);
        plant(elsewhere);
        try (var connection = db.getConnection()) {
            assertEquals(new FarmingStorage.Owner(player, 1), storage.revoke(connection, "A1").orElseThrow());
            assertTrue(storage.revoke(connection, "A1").isEmpty(), "두 번째 회수");
            assertTrue(storage.owners(connection).isEmpty());
            assertEquals(List.of(elsewhere), storage.crops(connection));
        }
        assertTrue(harvest(mine).isEmpty(), "회수된 밭의 작물은 보상 없음");
        assertEquals(Claim.CLAIMED, claim("A3", player, 1, 9), "회수 뒤 같은 슬롯 재구매 가능");
    }

    @Test
    void failedClaimChangesNothing() throws Exception {
        grant(player);
        db.down = true;
        assertThrows(SQLException.class, () -> claim("A1", player, 1, 9));
        db.down = false;
        try (var connection = db.getConnection()) {
            assertTrue(storage.owners(connection).isEmpty());
        }
        assertFalse(progress(player).isEmpty());
    }

    static <T> List<T> runTogether(List<Callable<T>> tasks) throws Exception {
        var pool = Executors.newFixedThreadPool(tasks.size());
        try {
            var start = new CountDownLatch(1);
            var futures = new ArrayList<Future<T>>();
            for (var task : tasks) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return task.call();
                }));
            }
            start.countDown();
            var results = new ArrayList<T>();
            for (var future : futures) {
                results.add(future.get());
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
