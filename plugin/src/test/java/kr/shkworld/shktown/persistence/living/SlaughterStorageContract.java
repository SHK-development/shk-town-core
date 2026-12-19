package kr.shkworld.shktown.persistence.living;

import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.time.ResetPeriod;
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
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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

    /**
     * 아이템화 전에 쌓인 DB 도전권 잔액을 만든다. 새 도전권은 DB에 쓰지 않으므로 코드에는 지급 메서드가 없고,
     * 시험에서만 지갑 줄을 직접 고친다 (지갑은 먼저 grant로 만들어 둔다).
     */
    void seedLegacyPasses(int amount) throws SQLException {
        try (var c = db.getConnection(); var statement = c.prepareStatement(
                "UPDATE slaughter_wallets SET passes = passes + ? WHERE player_uuid = ?")) {
            statement.setInt(1, amount);
            statement.setString(2, player.toString());
            assertEquals(1, statement.executeUpdate(), "지갑이 먼저 있어야 한다");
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
        seedLegacyPasses(2);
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
        assertEquals(Entry.ITEM, enter(1, DAY), "하루 3회와 예전 도전권을 다 썼으면 가방의 도전권 아이템이 필요하다");
        assertEquals(new Wallet(14, 0, 3, 0), wallet(DAY),
                "ITEM 판정은 DB를 바꾸지 않는다: 입장권을 차감하지 않고 입장 횟수 3도 늘지 않는다 (SLTITEM-REQ-004)");

        seedLegacyPasses(1);
        assertEquals(Entry.PASS, enter(3, DAY), "추가 도전에도 일반 입장권이 필요하다");
        assertEquals(new Wallet(11, 0, 3, 0), wallet(DAY));
        assertEquals(Entry.ITEM, enter(1, DAY), "예전 잔액이 없어진 뒤에야 아이템");
        assertEquals(Entry.DAILY, enter(1, DAY + 1), "다음 날 다시 3회");
    }

    @Test
    void legacyPassesAreSpentBeforeTheItemAndOnlyAfterDailyEntries() throws SQLException {
        // AC-005: 예전 DB 잔액 -> 아이템 순서, 일일 입장 3회가 먼저
        assertTrue(grant(10, false, DAY));
        seedLegacyPasses(2);
        for (int i = 0; i < ENTRY_LIMIT; i++) {
            assertEquals(Entry.DAILY, enter(1, DAY), "입장 3회 이내에는 도전권 잔액을 건드리지 않는다 (AC-003)");
        }
        assertEquals(2, wallet(DAY).passes());
        assertEquals(Entry.PASS, enter(1, DAY));
        assertEquals(Entry.PASS, enter(1, DAY));
        assertEquals(Entry.ITEM, enter(1, DAY));
        assertEquals(0, wallet(DAY).passes(), "잔액은 음수가 되지 않는다");
    }

    @Test
    void enterSlotIsItemWithoutTouchingTheDatabaseWhenNothingIsLeft() throws SQLException {
        // 지갑 줄이 없어도 오류 없이 ITEM (새 플레이어가 도전권 아이템만 들고 있는 경우는 입장권 단계에서 걸러진다)
        try (var c = db.getConnection()) {
            for (int i = 0; i < ENTRY_LIMIT; i++) {
                assertEquals(Entry.DAILY, storage.enterSlot(c, player, DAY, ENTRY_LIMIT));
            }
            assertEquals(Entry.ITEM, storage.enterSlot(c, player, DAY, ENTRY_LIMIT));
            assertEquals(Entry.ITEM, storage.enterSlot(c, player, DAY, ENTRY_LIMIT), "몇 번을 물어도 DB는 그대로");
        }
        assertEquals(ENTRY_LIMIT, wallet(DAY).entriesToday());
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
        seedLegacyPasses(1);
        for (int i = 0; i < ENTRY_LIMIT; i++) {
            enter(1, DAY);
        }
        assertEquals(Entry.PASS, enter(2, DAY));
        try (var c = db.getConnection()) {
            storage.cancelEntry(c, player, DAY, 2, Entry.PASS);
            storage.cancelEntry(c, player, DAY, 1, Entry.DAILY);
            assertThrows(IllegalArgumentException.class, () -> storage.cancelEntry(c, player, DAY, 1, Entry.NO_TICKETS));
            assertThrows(IllegalArgumentException.class, () -> storage.cancelEntry(c, player, DAY, 1, Entry.ITEM),
                    "ITEM 입장은 DB에 쓴 것이 없다: 아이템 반환은 호출자가 한다");
        }
        assertEquals(new Wallet(8, 1, 2, 0), wallet(DAY), "입장 3장·도전 2장 중 되돌린 2장·1장만 복구");
    }

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    /** 서울 12/20 시각의 기간 번호 (time.yml reset.slaughter가 period일 때). */
    private static long periodAt(String period, int hour, int minute, int second) {
        var at = LocalDateTime.of(2026, 12, 20, hour, minute, second).atZone(SEOUL).toInstant();
        return ResetPeriod.parse(period).periodStart(at, SEOUL);
    }

    private void useAllEntries(long period, Entry fourth) throws SQLException {
        for (int i = 0; i < ENTRY_LIMIT; i++) {
            assertEquals(Entry.DAILY, enter(1, period));
        }
        assertEquals(fourth, enter(1, period), "같은 기간에 한도를 넘는 입장은 없다");
    }

    @Test
    void twoHourBoundaryReopensThreePurchasesAndThreeEntriesButNotWithinThePeriod() throws SQLException {
        long before = periodAt("2h", 1, 59, 59);
        long after = periodAt("2h", 2, 0, 0);
        assertNotEquals(before, after, "02:00:00에 기간이 바뀐다");
        assertEquals(before, periodAt("2h", 0, 0, 0));
        assertEquals(after, periodAt("2h", 3, 59, 59));
        assertTrue(grant(3, true, before));
        assertFalse(grant(1, true, before), "같은 기간 중복 구매 불가");
        assertTrue(grant(20, false, before));
        useAllEntries(before, Entry.ITEM);

        // 경계 뒤: 구매 3장·입장 3회가 다시 열린다
        assertEquals(new Wallet(23 - ENTRY_LIMIT, 0, 0, 0), wallet(after));
        assertTrue(grant(3, true, after));
        assertFalse(grant(1, true, after));
        useAllEntries(after, Entry.ITEM);
        assertEquals(ENTRY_LIMIT, wallet(after).entriesToday());
        assertEquals(BASIC_LIMIT, wallet(after).basicBoughtToday());
    }

    @Test
    void stateAfterARestartComesOnlyFromTheStoredPeriodStart() throws SQLException {
        long first = periodAt("2h", 3, 0, 0);
        assertTrue(grant(3, true, first));
        assertTrue(grant(20, false, first));
        useAllEntries(first, Entry.ITEM);

        // 재기동: 새 저장소 객체와 새 연결. 메모리에는 아무것도 남지 않는다
        storage = new SlaughterStorage();
        assertEquals(ENTRY_LIMIT, wallet(first).entriesToday(), "같은 기간이면 사용량이 그대로");
        assertEquals(Entry.ITEM, enter(1, first));
        assertEquals(0, wallet(periodAt("2h", 4, 0, 0)).entriesToday(), "다음 기간이면 새로 센다");
        assertEquals(Entry.DAILY, enter(1, periodAt("2h", 4, 0, 0)));
    }

    @Test
    void oldEpochDayRecordsAreReadAsAnEarlierPeriod() throws SQLException {
        assertTrue(grant(30, false, DAY));
        useAllEntries(DAY, Entry.ITEM);
        // 예전 기록(epochDay 20,000)은 어떤 기간 시작 epoch 초보다 작아 새 기간으로 본다
        long period = periodAt("24h", 10, 0, 0);
        assertTrue(period > DAY);
        assertEquals(Entry.DAILY, enter(1, period));
        assertTrue(grant(3, true, period));
    }

    @Test
    void switchingBetweenOneTwoAndTwentyFourHoursNeverGivesAnEarlierPeriodAnExtraEntry() throws SQLException {
        assertTrue(grant(100, false, DAY));
        long day = periodAt("24h", 10, 30, 0);          // 00:00
        long twoHour = periodAt("2h", 10, 30, 0);        // 10:00
        long oneHour = periodAt("1h", 10, 30, 0);        // 10:00
        assertEquals(twoHour, oneHour, "1h와 2h는 같은 시각을 시작으로 볼 수 있다");
        useAllEntries(day, Entry.ITEM);

        // 24h -> 2h: 자정 기록은 10:00 기간보다 앞이라 새 기간으로 열린다
        useAllEntries(twoHour, Entry.ITEM);
        // 2h -> 24h: 이미 10:00 기록이 있어 자정 기간으로 되돌아가도 다시 열리지 않는다 (안전한 쪽)
        assertEquals(Entry.ITEM, enter(1, day), "이미 더 늦은 기간 기록이 있으면 이전 기간으로 되돌려 열지 않는다");
        assertEquals(ENTRY_LIMIT, wallet(twoHour).entriesToday());
        assertEquals(ENTRY_LIMIT, wallet(day).entriesToday(), "24h로 되돌려도 표시는 실제로 쓴 3회");
        // 다음 날 자정에는 24h도 열린다
        long nextDay = ResetPeriod.parse("24h").periodStart(
                LocalDateTime.of(2026, 12, 21, 0, 0, 0).atZone(SEOUL).toInstant(), SEOUL);
        assertEquals(Entry.DAILY, enter(1, nextDay));
    }

    @Test
    void lengtheningThePeriodMidwayKeepsCountingInsteadOfLocking() throws SQLException {
        // QA 묶음 4 결함: 2h 기간 중(06:00 시작) 1회 입장·구매 1장 뒤 24h로 늘리면, 새 기간 시작(00:00)이 기록보다 앞이다
        assertTrue(grant(100, false, DAY));
        long twoHour = periodAt("2h", 7, 0, 0);          // 06:00
        long day = periodAt("24h", 7, 0, 0);             // 00:00
        assertTrue(day < twoHour);
        assertEquals(Entry.DAILY, enter(1, twoHour));
        assertTrue(grant(1, true, twoHour));

        assertEquals(new Wallet(100, 0, 1, 1), wallet(day), "표시는 쓴 만큼");
        assertTrue(grant(2, true, day), "남은 기본 구매 2장");
        assertFalse(grant(1, true, day), "합쳐 한도 3장");
        assertEquals(Entry.DAILY, enter(1, day));
        assertEquals(Entry.DAILY, enter(1, day));
        assertEquals(Entry.ITEM, enter(1, day), "합쳐 한도 3회");

        // 되돌리기·운영자 초기화도 같은 기록을 찾는다
        try (var c = db.getConnection()) {
            storage.cancelEntry(c, player, day, 0, Entry.DAILY);
        }
        assertEquals(2, wallet(day).entriesToday());
        try (var c = db.getConnection()) {
            assertEquals(2, storage.resetEntries(c, player, day));
        }
        assertEquals(0, wallet(day).entriesToday());

        // 1m -> 2h: 짧은 기록(07:59)은 2h 기간(06:00)보다 늦어 이어서 센다
        long minute = periodAt("1m", 7, 59, 0);
        assertEquals(Entry.DAILY, enter(1, minute));
        assertEquals(1, wallet(twoHour).entriesToday());
        // 다음 24h 기간에는 새로 센다
        long nextDay = ResetPeriod.parse("24h").periodStart(
                LocalDateTime.of(2026, 12, 21, 0, 0, 0).atZone(SEOUL).toInstant(), SEOUL);
        assertEquals(new Wallet(99, 0, 0, 0), wallet(nextDay));
        assertTrue(grant(3, true, nextDay));
    }

    @Test
    void concurrentEntriesAcrossTheBoundaryStayWithinOneLimitPerPeriod() throws Exception {
        long before = periodAt("2h", 1, 59, 59);
        long after = periodAt("2h", 2, 0, 0);
        assertTrue(grant(100, false, before));
        var pool = Executors.newFixedThreadPool(12);
        var start = new CountDownLatch(1);
        var futures = new ArrayList<java.util.concurrent.Future<Entry>>();
        for (int i = 0; i < 12; i++) {
            long period = i % 2 == 0 ? before : after;
            Callable<Entry> task = () -> {
                start.await();
                return enter(1, period);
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
        // 경계에서 겹쳐도 새 기간이 먼저 기록되면 이전 기간은 거절된다: 두 기간 합쳐 최대 6회, 기간별 3회를 넘지 않는다
        assertTrue(daily >= ENTRY_LIMIT && daily <= 2 * ENTRY_LIMIT, "성공 " + daily);
        assertTrue(wallet(after).entriesToday() <= ENTRY_LIMIT);
        assertTrue(wallet(after).entriesToday() >= 1);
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
