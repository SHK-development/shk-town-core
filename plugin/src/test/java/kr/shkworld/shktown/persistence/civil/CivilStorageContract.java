package kr.shkworld.shktown.persistence.civil;

import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.civil.CivilStorage.Member;
import kr.shkworld.shktown.persistence.civil.CivilStorage.WorkDay;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.time.LocalDate;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 공무직 저장소의 약속: 소속은 한 사람당 하나, 근무 초는 날짜별로 더해지고, 같은 시간은 한 번만 지급 표시된다. */
abstract class CivilStorageContract {
    abstract DataSource newDatabase() throws Exception;

    private static final LocalDate DAY = LocalDate.of(2026, 12, 16);
    private final CivilStorage storage = new CivilStorage();
    private final UUID a = UUID.randomUUID();
    private DataSource db;

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
        storage.initialize(db);
        storage.initialize(db); // 두 번 불러도 된다
    }

    @Test
    void memberIsOnePerPlayerAndFoundByName() throws Exception {
        JdbcTransaction.run(db, c -> {
            storage.put(c, new Member(a, "Alice", "police", "officer"), "admin", 1);
            storage.put(c, new Member(a, "Alice", "police", "sergeant"), "head", 2);
            return null;
        });
        JdbcTransaction.run(db, c -> {
            assertEquals("sergeant", storage.member(c, a).orElseThrow().rank(), "직급 변경은 같은 행을 바꾼다");
            assertEquals(a, storage.memberByName(c, "police", "alice").orElseThrow().id(), "이름은 대소문자 무시");
            assertTrue(storage.memberByName(c, "medical", "alice").isEmpty(), "다른 기관에서는 찾지 않는다");
            assertEquals(1, storage.count(c, "police", "sergeant"));
            assertEquals(1, storage.countForUpdate(c, "police", "sergeant"));
            assertEquals(0, storage.countForUpdate(c, "police", "officer"));
            assertEquals(1, storage.members(c, "police").size());
            assertTrue(storage.remove(c, a));
            assertFalse(storage.remove(c, a));
            return null;
        });
    }

    @Test
    void workSecondsAddUpPerDayAndHoursArePaidOnce() throws Exception {
        var day = JdbcTransaction.run(db, c -> {
            assertEquals(WorkDay.EMPTY, storage.day(c, a, DAY));
            storage.addSeconds(c, a, DAY, "police", 2100, 1); // 35분
            return storage.addSeconds(c, a, DAY, "police", 1500, 2); // + 25분 = 60분
        });
        assertEquals(new WorkDay(3600, 0, false), day);
        JdbcTransaction.run(db, c -> {
            assertEquals(0, storage.day(c, a, DAY.plusDays(1)).workedSeconds(), "다음 날은 새로 센다");
            assertTrue(storage.markPaid(c, a, DAY, 1, 3));
            assertFalse(storage.markPaid(c, a, DAY, 1, 4), "같은 시간은 두 번 표시되지 않는다");
            assertFalse(storage.markPaid(c, a, DAY, 3, 4), "건너뛴 시간은 표시되지 않는다");
            storage.approveOvertime(c, a, DAY, "police", "head", 5);
            storage.approveOvertime(c, a, DAY.plusDays(1), "police", "head", 5);
            assertEquals(new WorkDay(3600, 1, true), storage.day(c, a, DAY));
            assertEquals(new WorkDay(0, 0, true), storage.day(c, a, DAY.plusDays(1)), "근무 전에도 승인할 수 있다");
            return null;
        });
    }

    /** POL-090: 승인 대기는 접속 여부와 무관하게 DB 기록으로 찾는다. 승인됐거나 기본 시간 이하·다른 날짜·다른 기관은 빠진다. */
    @Test
    void unapprovedListsTodaysUnapprovedWorkPastBasicHoursOfTheAgency() throws Exception {
        var b = UUID.randomUUID();
        var c2 = UUID.randomUUID();
        var d = UUID.randomUUID();
        var e = UUID.randomUUID();
        var rows = JdbcTransaction.run(db, c -> {
            storage.put(c, new Member(a, "Alice", "police", "officer"), "head", 1);
            storage.put(c, new Member(b, "Bob", "police", "officer"), "head", 1);
            storage.put(c, new Member(c2, "Carol", "police", "officer"), "head", 1);
            storage.put(c, new Member(d, "Dave", "medical", "gp"), "head", 1);
            storage.put(c, new Member(e, "Eve", "police", "officer"), "head", 1);
            storage.addSeconds(c, a, DAY, "police", 4 * 3600, 1); // 대기
            storage.addSeconds(c, b, DAY, "police", 4 * 3600, 1);
            storage.approveOvertime(c, b, DAY, "police", "head", 2); // 승인됨
            storage.addSeconds(c, c2, DAY, "police", 3 * 3600, 1); // 기본 시간 이하
            storage.addSeconds(c, d, DAY, "medical", 5 * 3600, 1); // 다른 기관
            storage.addSeconds(c, e, DAY.minusDays(1), "police", 5 * 3600, 1); // 어제
            return storage.unapproved(c, "police", DAY, 3 * 3600);
        });
        assertEquals(1, rows.size(), rows.toString());
        assertEquals(new Member(a, "Alice", "police", "officer"), rows.getFirst().member());
        assertEquals(new WorkDay(4 * 3600, 0, false), rows.getFirst().record());
    }

    @Test
    void dutyCap() throws Exception {
        JdbcTransaction.run(db, c -> {
            assertTrue(storage.cap(c, "police").isEmpty());
            storage.setCap(c, "police", 5, "head", 1);
            storage.setCap(c, "police", 4, "head", 2);
            assertEquals(4, storage.cap(c, "police").getAsInt());
            return null;
        });
    }

    @Test
    void alertLevelIsOnePerAgencyAndOverwritten() throws Exception {
        JdbcTransaction.run(db, c -> {
            assertTrue(storage.lockAlertLevel(c, "police").isEmpty());
            storage.setAlertLevel(c, "police", "caution", "deputy", 1);
            storage.setAlertLevel(c, "police", "emergency", "admin", 2);
            assertEquals(new CivilStorage.AlertLevel("emergency", 2), storage.lockAlertLevel(c, "police").orElseThrow());
            assertTrue(storage.lockAlertLevel(c, "cityhall").isEmpty());
            return null;
        });
    }

    @Test
    void armoryLogKeepsEveryActionNewestFirstPerAgency() throws Exception {
        var chief = UUID.randomUUID();
        var deputy = UUID.randomUUID();
        JdbcTransaction.run(db, c -> {
            assertTrue(storage.armoryLog(c, "police", 10).isEmpty());
            storage.recordArmory(c, "police", chief, "총감", true, "emergency", 100);
            storage.recordArmory(c, "police", deputy, "정감", false, "caution", 200);
            storage.recordArmory(c, "police", chief, "총감", true, "emergency", 300);
            storage.recordArmory(c, "medical", chief, "다른기관", true, "emergency", 400);
            var log = storage.armoryLog(c, "police", 10);
            assertEquals(3, log.size(), "다른 기관의 기록은 섞이지 않는다");
            assertEquals(300, log.get(0).at(), "가장 나중 기록이 먼저");
            assertTrue(log.get(0).open());
            assertEquals(chief, log.get(0).actor());
            assertEquals("총감", log.get(0).actorName());
            assertEquals("emergency", log.get(0).alertLevel());
            assertFalse(log.get(1).open());
            assertEquals("caution", log.get(1).alertLevel());
            assertEquals(2, storage.armoryLog(c, "police", 2).size(), "limit 만큼만");
            return null;
        });
    }

    @Test
    void rankQuotaIsPerAgencyAndRank() throws Exception {
        JdbcTransaction.run(db, c -> {
            assertTrue(storage.rankQuota(c, "medical", "professor").isEmpty());
            storage.setRankQuota(c, "medical", "professor", 5, "chief", 1);
            storage.setRankQuota(c, "medical", "professor", 3, "chief", 2);
            storage.setRankQuota(c, "medical", "intern", 0, "chief", 3);
            assertEquals(3, storage.rankQuota(c, "medical", "professor").getAsInt());
            assertEquals(0, storage.rankQuota(c, "medical", "intern").getAsInt());
            assertTrue(storage.rankQuota(c, "police", "professor").isEmpty());
            return null;
        });
    }
}
