package kr.shkworld.shktown.persistence.license;

import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 생활 경험치는 현재 등급의 승급 기준까지만 쌓인다 (2026-12-15 공동 검수: 낚시 2,502 / 2,500). */
class LifeExperienceLimitTest {
    private final LifeLicenseRepository licenses = new LifeLicenseRepository();
    private final UUID player = UUID.randomUUID();
    private JdbcDataSource db;

    @BeforeEach
    void setUp() throws Exception {
        db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        LifeLicenseSchema.initialize(db);
        licenses.limitExperience(LicenseType.FISHING, Map.of(9, 2_500, 8, 5_000));
    }

    private void grant(int grade, int experience) throws Exception {
        JdbcTransaction.run(db, c -> licenses.grantIfMissing(c, player, LicenseType.FISHING, grade, experience));
    }

    private int give(int experience) throws Exception {
        return JdbcTransaction.run(db, c -> licenses.grantExperience(c, player, LicenseType.FISHING, experience));
    }

    private LifeLicenseRepository.Progress progress() throws Exception {
        return JdbcTransaction.run(db, c -> licenses.findProgress(c, player, LicenseType.FISHING).orElseThrow());
    }

    @Test
    void grantsOnlyTheRemainderAndThenNothing() throws Exception {
        grant(9, 2_499);
        assertEquals(1, give(2), "남은 1만 적립");
        assertEquals(0, give(2), "이미 기준이면 0");
        assertEquals(new LifeLicenseRepository.Progress(9, 2_500), progress());
    }

    @Test
    void exactlyAtTheRequirementGrantsNothing() throws Exception {
        grant(9, 2_500);
        assertEquals(0, give(2));
        assertEquals(2_500, progress().experience());
    }

    @Test
    void valueAlreadyOverTheRequirementIsNotRaisedNorLowered() throws Exception {
        grant(9, 2_502); // 공동 검수 때 남은 값. 줄이는 것은 데이터 변경이라 하지 않는다
        assertEquals(0, give(2));
        assertEquals(2_502, progress().experience());
    }

    @Test
    void gradeWithoutAPromotionHasNoLimitAndOtherLicensesAreUntouched() throws Exception {
        grant(5, 40_000);
        assertEquals(2, give(2), "승급 기준이 없는 최고 등급은 상한 없음");
        JdbcTransaction.run(db, c -> licenses.grantIfMissing(c, player, LicenseType.MINING, 9, 2_500));
        assertEquals(2, (int) JdbcTransaction.run(db, c -> licenses.grantExperience(c, player, LicenseType.MINING, 2)),
                "상한을 등록하지 않은 직업은 그대로");
    }

    @Test
    void missingLicenseIsMinusOne() throws Exception {
        assertEquals(-1, give(2));
    }

    @Test
    void floorCapAppliesOnlyAtOrBelowItsGrade() throws Exception {
        licenses.limitExperienceAtOrBelow(LicenseType.FISHING, 5, 15_000);
        assertEquals(2_500, licenses.experienceLimit(LicenseType.FISHING, 9), "승급 기준이 우선");
        assertEquals(-1, licenses.experienceLimit(LicenseType.FISHING, 6), "등록 안 된 6급");
        assertEquals(15_000, licenses.experienceLimit(LicenseType.FISHING, 5));
        assertEquals(15_000, licenses.experienceLimit(LicenseType.FISHING, 3));
    }

    @Test
    void concurrentGrantsNeverPassTheRequirement() throws Exception {
        grant(9, 2_490);
        var pool = Executors.newFixedThreadPool(4);
        var ready = new CountDownLatch(1);
        try {
            var futures = new ArrayList<Future<Integer>>();
            for (int i = 0; i < 8; i++) {
                futures.add(pool.submit(() -> {
                    ready.await(10, TimeUnit.SECONDS);
                    return give(3);
                }));
            }
            ready.countDown();
            int total = 0;
            for (var future : futures) {
                total += future.get(30, TimeUnit.SECONDS);
            }
            assertEquals(10, total, "실제 적립량의 합 = 남은 양");
            assertEquals(2_500, progress().experience());
        } finally {
            pool.shutdownNow();
        }
    }
}
