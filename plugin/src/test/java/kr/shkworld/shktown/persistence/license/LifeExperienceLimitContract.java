package kr.shkworld.shktown.persistence.license;

import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 생활 경험치는 현재 등급의 승급 기준까지만 쌓인다 (2026-12-15 공동 검수: 낚시 2,502 / 2,500). H2와 MySQL 8.4에서 같은
 * 테스트를 실행한다. 운영 경로(PlayerTasks)는 자동 커밋 연결을 쓰므로 그 동시성도 확인한다 (QA 지적 2026-12-15).
 */
abstract class LifeExperienceLimitContract {
    abstract DataSource newDatabase() throws Exception;

    private final LifeLicenseRepository licenses = new LifeLicenseRepository();
    private final UUID player = UUID.randomUUID();
    private DataSource db;

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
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
    void concurrentAutoCommitGrantsNeverPassTheRequirement() throws Exception {
        // 운영과 같은 자동 커밋 연결 (PlayerTasks): 잠금 읽기 뒤 조건부 UPDATE가 각자 바로 커밋된다
        grant(9, 2_490);
        var pool = Executors.newFixedThreadPool(8);
        var ready = new CountDownLatch(1);
        try {
            var futures = new ArrayList<Future<Integer>>();
            for (int i = 0; i < 8; i++) {
                futures.add(pool.submit(() -> {
                    ready.await(10, TimeUnit.SECONDS);
                    try (var c = db.getConnection()) {
                        c.setAutoCommit(true);
                        return licenses.grantExperience(c, player, LicenseType.FISHING, 3);
                    }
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
