package kr.shkworld.shktown.persistence.living;

import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.time.ResetPeriod;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.persistence.license.LifeLicenseSchema;
import kr.shkworld.shktown.testsupport.SwitchableDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static kr.shkworld.shktown.core.license.LicenseType.MINING;
import static kr.shkworld.shktown.core.license.LicenseType.WOODCUTTING;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 일일 납품 기록 계약 (POLICIES-POL-026, RESOURCE-NODE-DEC-004 D1). 직업·퀘스트별 하루 1회, 기존 벌목 기록 복사의
 * 멱등성과 실패 시 무변경. H2와 MySQL 8.4에서 같은 테스트를 실행한다.
 */
abstract class LivingDeliveryStorageContract {
    static final long DAY = 20_000;

    SwitchableDataSource db;
    LivingDeliveryStorage storage = new LivingDeliveryStorage(null, new LifeLicenseRepository());
    UUID player = UUID.randomUUID();

    abstract DataSource newDatabase() throws SQLException;

    @BeforeEach
    void setUpDatabase() throws Exception {
        db = new SwitchableDataSource(newDatabase());
        LifeLicenseSchema.initialize(db);
        storage.initialize(db);
    }

    boolean reserve(UUID id, LicenseType type, String tier, long day) throws SQLException {
        try (var connection = db.getConnection()) {
            return storage.reserveDay(connection, id, type, tier, day);
        }
    }

    @Test
    void eachJobAndQuestIsOncePerDayIndependently() throws Exception {
        assertTrue(reserve(player, WOODCUTTING, "e", DAY));
        assertFalse(reserve(player, WOODCUTTING, "e", DAY), "같은 날 같은 퀘스트 재납품");
        assertTrue(reserve(player, WOODCUTTING, "d", DAY), "퀘스트끼리 독립");
        assertTrue(reserve(player, MINING, "석탄", DAY), "벌목 납품이 채광 납품을 막지 않음");
        assertTrue(reserve(player, MINING, "e", DAY), "같은 퀘스트 키라도 직업이 다르면 독립");
        assertFalse(reserve(player, MINING, "석탄", DAY));
        assertTrue(reserve(UUID.randomUUID(), MINING, "석탄", DAY), "플레이어끼리 독립");
        assertTrue(reserve(player, WOODCUTTING, "e", DAY + 1), "다음 날 재개");
        assertFalse(reserve(player, WOODCUTTING, "e", DAY), "지난 날짜로 되돌리지 않음");
    }

    @Test
    void releaseReturnsOnlyThatJobsQuestForThatDay() throws Exception {
        assertTrue(reserve(player, MINING, "철", DAY));
        assertTrue(reserve(player, WOODCUTTING, "c", DAY));
        try (var connection = db.getConnection()) {
            storage.releaseDay(connection, player, MINING, "철", DAY - 1);
            assertFalse(storage.reserveDay(connection, player, MINING, "철", DAY), "다른 날짜 해제는 무효");
            storage.releaseDay(connection, player, MINING, "철", DAY);
        }
        assertTrue(reserve(player, MINING, "철", DAY));
        assertFalse(reserve(player, WOODCUTTING, "c", DAY), "다른 직업의 기록은 그대로");
    }

    /** S9 M1: 한글 퀘스트 키(채광 석탄·구리·철)는 서로 다른 행이다. DB 기본 문자셋이 utf8mb4가 아니어도 같아야 한다. */
    @Test
    void koreanQuestKeysAreDistinct() throws Exception {
        assertTrue(reserve(player, MINING, "석탄", DAY));
        assertTrue(reserve(player, MINING, "구리", DAY), "석탄 납품이 구리를 막지 않음");
        assertTrue(reserve(player, MINING, "철", DAY));
        assertFalse(reserve(player, MINING, "구리", DAY));
        assertEquals(3, count("SELECT COUNT(*) FROM life_deliveries WHERE license_id = 'mining'"));
        assertEquals(1, count("SELECT COUNT(*) FROM life_deliveries WHERE tier = '구리'"), "저장된 키가 그대로 조회됨");
    }

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private static long periodAt(String period, int day, int hour, int minute, int second) {
        var at = LocalDateTime.of(2026, 12, day, hour, minute, second).atZone(SEOUL).toInstant();
        return ResetPeriod.parse(period).periodStart(at, SEOUL);
    }

    private boolean done(UUID id, LicenseType type, String tier, long period) throws SQLException {
        try (var connection = db.getConnection()) {
            return storage.doneToday(connection, id, type, tier, period);
        }
    }

    @Test
    void twoHourBoundaryReopensTheDeliveryButNeverTwiceInOnePeriod() throws Exception {
        long before = periodAt("2h", 20, 1, 59, 59);
        long after = periodAt("2h", 20, 2, 0, 0);
        assertTrue(reserve(player, WOODCUTTING, "e", before));
        assertFalse(reserve(player, WOODCUTTING, "e", periodAt("2h", 20, 0, 0, 0)), "같은 기간(00:00~01:59:59) 중복 납품 불가");
        assertTrue(done(player, WOODCUTTING, "e", before));
        assertFalse(done(player, WOODCUTTING, "e", after), "02:00:00부터는 새 기간이라 완료가 아니다");

        assertTrue(reserve(player, WOODCUTTING, "e", after), "경계 뒤 다시 납품할 수 있다");
        assertFalse(reserve(player, WOODCUTTING, "e", periodAt("2h", 20, 3, 59, 59)));
        assertFalse(reserve(player, WOODCUTTING, "e", before), "경계 뒤에 이전 기간으로 되돌려 다시 받지 않는다");
        assertTrue(reserve(player, WOODCUTTING, "e", periodAt("2h", 20, 4, 0, 0)));
    }

    @Test
    void recordsComeOnlyFromTheStoredPeriodStartSoARestartKeepsTheState() throws Exception {
        long period = periodAt("2h", 20, 5, 0, 0);
        assertTrue(reserve(player, MINING, "철", period));
        storage = new LivingDeliveryStorage(null, new LifeLicenseRepository()); // 재기동: 메모리 상태 없음
        assertFalse(reserve(player, MINING, "철", period));
        assertTrue(done(player, MINING, "철", period));
        assertTrue(reserve(player, MINING, "철", periodAt("2h", 20, 6, 0, 0)));
    }

    @Test
    void changingThePeriodLengthNeverReopensAnEarlierPeriodAndOldEpochDaysAreEarlier() throws Exception {
        assertTrue(reserve(player, MINING, "구리", DAY), "예전 epochDay 기록");
        long daily = periodAt("24h", 20, 10, 30, 0);
        assertTrue(reserve(player, MINING, "구리", daily), "옛 epochDay(2만)는 어떤 기간 번호보다 작다");
        // 24h -> 2h: 자정 기록 뒤 10:00 기간은 새 기간
        assertTrue(reserve(player, MINING, "구리", periodAt("2h", 20, 10, 30, 0)));
        // 2h -> 1h: 같은 10:00 시작이면 같은 기간
        assertFalse(reserve(player, MINING, "구리", periodAt("1h", 20, 10, 59, 0)));
        assertTrue(reserve(player, MINING, "구리", periodAt("1h", 20, 11, 0, 0)));
        // 1h -> 24h로 돌려도 11:00 기록이 자정보다 늦어 같은 날에는 다시 열리지 않는다 (안전한 쪽)
        assertFalse(reserve(player, MINING, "구리", daily));
        assertTrue(reserve(player, MINING, "구리", periodAt("24h", 21, 0, 0, 0)), "다음 자정에는 열린다");
    }

    @Test
    void concurrentReservationsAroundTheBoundaryNeverPayTwiceInOnePeriod() throws Exception {
        long before = periodAt("2h", 20, 1, 59, 59);
        long after = periodAt("2h", 20, 2, 0, 0);
        int threads = 10;
        var pool = Executors.newFixedThreadPool(threads);
        try {
            var start = new CountDownLatch(1);
            var results = new ArrayList<Future<Boolean>>();
            for (int i = 0; i < threads; i++) {
                long period = i % 2 == 0 ? before : after;
                Callable<Boolean> task = () -> {
                    start.await();
                    return reserve(player, MINING, "금", period);
                };
                results.add(pool.submit(task));
            }
            start.countDown();
            int succeeded = 0;
            for (var result : results) {
                succeeded += result.get() ? 1 : 0;
            }
            // 이전 기간 1번, 새 기간 1번이 최대이고 (새 기간이 먼저 기록되면 이전 기간은 거절된다), 기간당 두 번은 없다
            assertTrue(succeeded == 1 || succeeded == 2, "성공 " + succeeded);
            assertTrue(done(player, MINING, "금", after));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentReservationsSucceedOnce() throws Exception {
        int threads = 8;
        var pool = Executors.newFixedThreadPool(threads);
        try {
            var start = new CountDownLatch(1);
            var results = new ArrayList<Future<Boolean>>();
            for (int i = 0; i < threads; i++) {
                Callable<Boolean> task = () -> {
                    start.await();
                    return reserve(player, MINING, "구리", DAY);
                };
                results.add(pool.submit(task));
            }
            start.countDown();
            int succeeded = 0;
            for (var result : results) {
                succeeded += result.get() ? 1 : 0;
            }
            assertEquals(1, succeeded);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void copyOfWoodcuttingRecordsIsIdempotentAndNeverOverwrites() throws Exception {
        var other = UUID.randomUUID();
        oldRecord(player, "e", DAY);
        oldRecord(player, "d", DAY - 3);
        oldRecord(other, "c", DAY);
        assertTrue(reserve(player, WOODCUTTING, "e", DAY + 5), "새 테이블에 이미 있는 더 최근 기록");

        assertEquals(2, storage.copyWoodcuttingDeliveries(db));
        assertEquals(DAY + 5, day(player, "e"), "새 테이블 값을 덮어쓰지 않음");
        assertEquals(DAY - 3, day(player, "d"));
        assertEquals(DAY, day(other, "c"));

        assertEquals(0, storage.copyWoodcuttingDeliveries(db), "두 번째 실행은 아무것도 바꾸지 않음");
        assertEquals(DAY + 5, day(player, "e"));
        assertEquals(DAY - 3, day(player, "d"));
        assertEquals(3, count("SELECT COUNT(*) FROM life_deliveries"));
        assertEquals(0, count("SELECT COUNT(*) FROM life_deliveries WHERE license_id <> 'woodcutting'"),
                "벌목 기록은 다른 직업으로 복사되지 않음");

        assertFalse(reserve(other, WOODCUTTING, "c", DAY), "복사된 오늘 기록이 재납품을 막음");
        assertTrue(reserve(player, WOODCUTTING, "d", DAY), "복사된 과거 기록은 오늘 납품을 막지 않음");
    }

    @Test
    void copyFailureThrowsSoDeliveriesStayDisabled() throws Exception {
        oldRecord(player, "e", DAY);
        db.down = true;
        assertThrows(SQLException.class, () -> storage.copyWoodcuttingDeliveries(db));
        db.down = false;
        assertEquals(0, count("SELECT COUNT(*) FROM life_deliveries"), "실패 시 아무것도 쓰지 않음");
    }

    @Test
    void legacySkriptDeliveriesAreImportedIntoLifeDeliveries() throws Exception {
        try (var connection = db.getConnection()) {
            assertEquals(new LifeLicenseRepository.Progress(7, 120), storage.progress(connection, player,
                    WOODCUTTING, new LivingDeliveryStorage.Legacy(7, 120, Map.of("e", DAY))).orElseThrow());
        }
        assertFalse(reserve(player, WOODCUTTING, "e", DAY));
        assertTrue(reserve(player, MINING, "e", DAY));
        assertTrue(reserve(player, WOODCUTTING, "d", DAY));
    }

    @Test
    void onlyWoodcuttingReadsSkriptVariables() {
        // plugin이 null이라 벌목은 Skript 조회 중 예외가 나야 하고, 채광은 조회 자체를 하지 않는다.
        assertEquals(LivingDeliveryStorage.Legacy.EMPTY, storage.legacyFor(MINING, player));
        assertThrows(NullPointerException.class, () -> storage.legacyFor(WOODCUTTING, player));
    }

    void oldRecord(UUID id, String tier, long day) throws SQLException {
        try (var connection = db.getConnection();
             var statement = connection.prepareStatement(
                     "INSERT INTO woodcutting_deliveries (player_uuid, tier, day_number) VALUES (?, ?, ?)")) {
            statement.setString(1, id.toString());
            statement.setString(2, tier);
            statement.setLong(3, day);
            statement.executeUpdate();
        }
    }

    long day(UUID id, String tier) throws SQLException {
        try (var connection = db.getConnection();
             var statement = connection.prepareStatement(
                     "SELECT day_number FROM life_deliveries WHERE player_uuid = ? AND license_id = 'woodcutting' AND tier = ?")) {
            statement.setString(1, id.toString());
            statement.setString(2, tier);
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                return rows.getLong(1);
            }
        }
    }

    long count(String sql) throws SQLException {
        try (var connection = db.getConnection(); var statement = connection.createStatement();
             var rows = statement.executeQuery(sql)) {
            rows.next();
            return rows.getLong(1);
        }
    }
}
