package kr.shkworld.shktown.persistence.living;

import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.persistence.license.LifeLicenseSchema;
import kr.shkworld.shktown.persistence.living.SlaughterStorage.Entry;
import kr.shkworld.shktown.persistence.living.SlaughterStorage.Wallet;
import kr.shkworld.shktown.testsupport.SwitchableDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 도축 입장권·추가 도전권·일일 제한 계약 (slaughter.md 4장)과 5급 경험치 상한. 제한 초과·잔액 부족은 아무것도 바꾸지
 * 않고, 날이 바뀌면 다시 세며, 동시 요청에서도 한도를 넘지 않는다. H2와 MySQL 8.4에서 같은 테스트를 실행한다.
 */
abstract class SlaughterStorageContract {
    static final long DAY = 20_000;
    static final int BASIC_LIMIT = 3;
    static final int ENTRY_LIMIT = 3;

    SwitchableDataSource db;
    SlaughterStorage storage = new SlaughterStorage();
    LifeLicenseRepository licenses = new LifeLicenseRepository();
    UUID player = UUID.randomUUID();

    abstract DataSource newDatabase() throws SQLException;

    @BeforeEach
    void setUpDatabase() throws Exception {
        db = new SwitchableDataSource(newDatabase());
        LifeLicenseSchema.initialize(db);
        storage.initialize(db);
    }

    boolean grant(int amount, boolean basic, long day) throws SQLException {
        try (var c = db.getConnection()) {
            return storage.grantTickets(c, player, amount, basic, day, BASIC_LIMIT);
        }
    }

    Entry enter(int tickets, long day) throws SQLException {
        try (var c = db.getConnection()) {
            return storage.enter(c, player, day, tickets, ENTRY_LIMIT);
        }
    }

    Wallet wallet(long day) throws SQLException {
        try (var c = db.getConnection()) {
            return storage.wallet(c, player, day);
        }
    }

    @Test
    void resetEntriesClearsOnlyTodaysEntryCountAndKeepsTicketsAndPasses() throws SQLException {
        assertTrue(grant(2, true, DAY));
        assertTrue(grant(10, false, DAY));
        try (var c = db.getConnection()) {
            storage.addPasses(c, player, 2);
        }
        assertEquals(Entry.DAILY, enter(1, DAY));
        assertEquals(Entry.DAILY, enter(1, DAY));
        Wallet before = wallet(DAY);
        assertEquals(2, before.entriesToday());

        try (var c = db.getConnection()) {
            assertEquals(2, storage.resetEntries(c, player, DAY), "초기화 전 사용 횟수를 돌려준다");
            assertEquals(0, storage.resetEntries(c, player, DAY), "이미 0이면 0");
            assertEquals(0, storage.resetEntries(c, UUID.randomUUID(), DAY), "기록이 없는 플레이어도 오류 없이 0");
        }
        Wallet after = wallet(DAY);
        assertEquals(new Wallet(before.tickets(), before.passes(), 0, before.basicBoughtToday()), after,
                "입장 횟수만 0, 입장권·추가 도전권·구매 횟수는 그대로");
        for (int i = 0; i < ENTRY_LIMIT; i++) {
            assertEquals(Entry.DAILY, enter(1, DAY), "초기화 뒤 일일 한도(3회)가 다시 열린다");
        }
        assertEquals(Entry.PASS, enter(1, DAY), "한도 정책은 그대로: 4번째는 추가 도전권");
    }

    @Test
    void basicTicketsStopAtDailyLimitAndResetNextDay() throws SQLException {
        assertTrue(grant(2, true, DAY));
        assertFalse(grant(2, true, DAY), "2 + 2 > 3: 거절하고 아무것도 바꾸지 않는다");
        assertTrue(grant(1, true, DAY));
        assertFalse(grant(1, true, DAY));
        assertEquals(new Wallet(3, 0, 0, 3), wallet(DAY));

        assertTrue(grant(3, true, DAY + 1), "다음 날 다시 3장");
        assertEquals(new Wallet(6, 0, 0, 3), wallet(DAY + 1));
        assertFalse(grant(1, true, DAY), "이전 날(시계 역행)로는 구매 기록을 늘리지 않는다");
    }

    @Test
    void extraTicketsAreUnlimitedAndDoNotCountAsBasic() throws SQLException {
        assertTrue(grant(3, true, DAY));
        assertTrue(grant(50, false, DAY));
        assertEquals(new Wallet(53, 0, 0, 3), wallet(DAY));
    }

    @Test
    void revokeUndoesGrantOnlyWhenTicketsRemain() throws SQLException {
        assertTrue(grant(2, true, DAY));
        try (var c = db.getConnection()) {
            assertTrue(storage.revokeTickets(c, player, 2, true, DAY));
            assertFalse(storage.revokeTickets(c, player, 1, false, DAY), "잔액 0에서 되돌리지 않는다 (음수 금지)");
        }
        assertEquals(new Wallet(0, 0, 0, 0), wallet(DAY), "구매 한도도 되돌린다");
    }

    @Test
    void entryConsumesTicketsAndDailyEntriesThenPasses() throws SQLException {
        assertEquals(Entry.NO_TICKETS, enter(1, DAY), "지갑이 없으면 입장권 부족");
        assertTrue(grant(20, false, DAY));
        assertEquals(Entry.DAILY, enter(3, DAY));
        assertEquals(Entry.DAILY, enter(1, DAY));
        assertEquals(Entry.DAILY, enter(2, DAY));
        assertEquals(Entry.NO_ENTRIES, enter(1, DAY), "하루 3회, 도전권 없음");
        assertEquals(new Wallet(14, 0, 3, 0), wallet(DAY), "실패한 입장은 입장권을 차감하지 않는다");

        try (var c = db.getConnection()) {
            assertEquals(1, storage.addPasses(c, player, 1));
        }
        assertEquals(Entry.PASS, enter(3, DAY), "추가 도전에도 일반 입장권이 필요하다");
        assertEquals(new Wallet(11, 0, 3, 0), wallet(DAY));
        assertEquals(Entry.DAILY, enter(1, DAY + 1), "다음 날 다시 3회");
    }

    @Test
    void entryWithoutEnoughTicketsChangesNothing() throws SQLException {
        assertTrue(grant(2, false, DAY));
        assertEquals(Entry.NO_TICKETS, enter(3, DAY));
        assertEquals(new Wallet(2, 0, 0, 0), wallet(DAY));
    }

    @Test
    void cancelEntryRestoresTicketsAndTheUsedEntry() throws SQLException {
        assertTrue(grant(10, false, DAY));
        try (var c = db.getConnection()) {
            storage.addPasses(c, player, 1);
        }
        for (int i = 0; i < ENTRY_LIMIT; i++) {
            enter(1, DAY);
        }
        assertEquals(Entry.PASS, enter(2, DAY));
        try (var c = db.getConnection()) {
            storage.cancelEntry(c, player, DAY, 2, Entry.PASS);
            storage.cancelEntry(c, player, DAY, 1, Entry.DAILY);
            assertThrows(IllegalArgumentException.class, () -> storage.cancelEntry(c, player, DAY, 1, Entry.NO_TICKETS));
        }
        assertEquals(new Wallet(8, 1, 2, 0), wallet(DAY), "입장 3장·도전 2장 중 되돌린 2장·1장만 복구");
    }

    @Test
    void concurrentEntriesNeverExceedTheDailyLimit() throws Exception {
        assertTrue(grant(30, false, DAY));
        var pool = Executors.newFixedThreadPool(8);
        var start = new CountDownLatch(1);
        var futures = new ArrayList<java.util.concurrent.Future<Entry>>();
        for (int i = 0; i < 8; i++) {
            Callable<Entry> task = () -> {
                start.await();
                return enter(1, DAY);
            };
            futures.add(pool.submit(task));
        }
        start.countDown();
        int daily = 0;
        for (var future : futures) {
            if (future.get() == Entry.DAILY) {
                daily++;
            }
        }
        pool.shutdown();
        assertEquals(ENTRY_LIMIT, daily);
        assertEquals(new Wallet(30 - ENTRY_LIMIT, 0, ENTRY_LIMIT, 0), wallet(DAY));
    }

    @Test
    void experienceStopsAtTheCapOnlyAtTheTopGrade() throws SQLException {
        JdbcTransaction.run(db, c -> {
            licenses.grantIfMissing(c, player, LicenseType.SKINNING, 6, 14_990);
            return null;
        });
        licenses.limitExperienceAtOrBelow(LicenseType.SKINNING, 5, 15_000); // 6급 승급 기준은 등록하지 않음
        try (var c = db.getConnection()) {
            assertEquals(20, licenses.grantExperience(c, player, LicenseType.SKINNING, 20));
            assertEquals(15_010, licenses.findProgress(c, player, LicenseType.SKINNING).orElseThrow().experience(),
                    "6급은 (이 테스트에서) 상한 없음");
            c.createStatement().executeUpdate("UPDATE life_license_progress SET grade = 5, experience = 14990 WHERE"
                    + " player_uuid = '" + player + "'"); // 5급, 상한 10 전
            assertEquals(5, licenses.grantExperience(c, player, LicenseType.SKINNING, 5));
            assertEquals(5, licenses.grantExperience(c, player, LicenseType.SKINNING, 5));
            assertEquals(0, licenses.grantExperience(c, player, LicenseType.SKINNING, 5), "이미 상한이면 0");
            assertEquals(15_000, licenses.findProgress(c, player, LicenseType.SKINNING).orElseThrow().experience());
            assertEquals(-1, licenses.grantExperience(c, UUID.randomUUID(), LicenseType.SKINNING, 5),
                    "라이센스 기록이 없으면 -1");
        }
    }
}
