package kr.shkworld.shktown.persistence.license;

import kr.shkworld.shktown.core.license.ExperienceEdit;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.license.ProfessionalGrade;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** 전문 성장 기록의 약속: 장착 중에만 경험치, 승급은 조건부 한 번, 재취득은 성장 기록 유지. */
abstract class ProfessionalProgressContract {
    abstract DataSource newDatabase() throws Exception;

    private final ProfessionalProgressRepository repository = new ProfessionalProgressRepository();
    private final UUID player = UUID.randomUUID();
    private DataSource db;

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
        ProfessionalLicenseSchema.initialize(db);
    }

    private <T> T tx(JdbcTransaction.Work<T> work) throws Exception {
        return JdbcTransaction.run(db, work);
    }

    private boolean ok(JdbcTransaction.Work<Boolean> work) throws Exception {
        return JdbcTransaction.run(db, work);
    }

    private ProfessionalProgressRepository.Progress progress() throws Exception {
        return tx(c -> repository.find(c, player, LicenseType.WOODWORKING).orElseThrow());
    }

    private void equip() throws Exception {
        tx(c -> {
            try (var s = c.prepareStatement("INSERT INTO active_professional_licenses VALUES (?, 'woodworking')")) {
                s.setString(1, player.toString());
                return s.executeUpdate();
            }
        });
    }

    @Test
    void grantStartsAtGradeThreeAndIsIdempotent() throws Exception {
        assertTrue(ok(c -> repository.grant(c, player, LicenseType.WOODWORKING)));
        assertFalse(ok(c -> repository.grant(c, player, LicenseType.WOODWORKING)));
        assertEquals(new ProfessionalProgressRepository.Progress(ProfessionalGrade.GRADE_3, 0, true, false), progress());
    }

    @Test
    void experienceIsAddedOnlyWhileEquipped() throws Exception {
        tx(c -> repository.grant(c, player, LicenseType.WOODWORKING));
        assertFalse(ok(c -> repository.addExperience(c, player, LicenseType.WOODWORKING, 2)), "보유만 하고 장착 안 함");
        equip();
        assertTrue(ok(c -> repository.addExperience(c, player, LicenseType.WOODWORKING, 2)));
        assertTrue(ok(c -> repository.addExperience(c, player, LicenseType.WOODWORKING, 3)));
        assertEquals(5, progress().experience());
        assertFalse(ok(c -> repository.addExperience(c, player, LicenseType.SMELTING, 2)), "다른 라이선스는 없음");
    }

    @Test
    void promotionNeedsGradeExperienceAndOwnership() throws Exception {
        tx(c -> repository.grant(c, player, LicenseType.WOODWORKING));
        equip();
        tx(c -> repository.addExperience(c, player, LicenseType.WOODWORKING, 9_999));
        int grade3 = ProfessionalGrade.GRADE_3.number();
        assertFalse(ok(c -> repository.promote(c, player, LicenseType.WOODWORKING, grade3, 10_000)), "경험치 부족");
        tx(c -> repository.addExperience(c, player, LicenseType.WOODWORKING, 1));
        assertFalse(ok(c -> repository.promote(c, player, LicenseType.WOODWORKING,
                ProfessionalGrade.GRADE_2.number(), 0)), "등급 불일치");
        assertTrue(ok(c -> repository.promote(c, player, LicenseType.WOODWORKING, grade3, 10_000)));
        assertEquals(new ProfessionalProgressRepository.Progress(ProfessionalGrade.PRE_GRADE_2, 0, true, true), progress());
        assertThrows(IllegalArgumentException.class,
                () -> repository.promote(null, player, LicenseType.WOODWORKING, ProfessionalGrade.GRADE_1.number(), 0));
    }

    @Test
    void adminGradeSetsTheGradeExactlyAndResetsExperienceKeepingOwnershipAndEquip() throws Exception {
        // 목적: /shkpro grade — 등급을 정한 값으로 바꾸고 경험치만 0으로, 보유·장착은 그대로 둔다. 이전 값을 돌려준다.
        tx(c -> repository.grant(c, player, LicenseType.WOODWORKING));
        equip();
        tx(c -> repository.addExperience(c, player, LicenseType.WOODWORKING, 7));
        var before = tx(c -> repository.setGrade(c, player, LicenseType.WOODWORKING, ProfessionalGrade.GRADE_1)).orElseThrow();
        assertEquals(new ProfessionalProgressRepository.Progress(ProfessionalGrade.GRADE_3, 7, true, true), before);
        assertEquals(new ProfessionalProgressRepository.Progress(ProfessionalGrade.GRADE_1, 0, true, true), progress());
        // 낮추는 것도 된다 (오류 복구)
        tx(c -> repository.setGrade(c, player, LicenseType.WOODWORKING, ProfessionalGrade.GRADE_2));
        assertEquals(ProfessionalGrade.GRADE_2, progress().grade());
    }

    @Test
    void adminGradeChangesNothingWithoutAGrowthRecordAndRejectsLifeLicenses() throws Exception {
        assertTrue(tx(c -> repository.setGrade(c, player, LicenseType.WOODWORKING, ProfessionalGrade.GRADE_1)).isEmpty());
        assertTrue(tx(c -> repository.find(c, player, LicenseType.WOODWORKING)).isEmpty(), "없는 기록을 만들지 않는다");
        assertThrows(IllegalArgumentException.class,
                () -> repository.setGrade(null, player, LicenseType.FISHING, ProfessionalGrade.GRADE_1));
    }

    @Test
    void adminEditChangesOnlyExperienceEvenWhenNotEquipped() throws Exception {
        repository.limitExperience(LicenseType.WOODWORKING, java.util.Map.of(ProfessionalGrade.GRADE_3, 10_000));
        assertTrue(edit("+5").isEmpty(), "성장 기록이 없으면 만들지 않는다");
        tx(c -> repository.grant(c, player, LicenseType.WOODWORKING));
        assertEquals(new ExperienceEdit.Change("3급", 0, 10_000, 10_000), edit("+20000").orElseThrow());
        assertEquals(new ProfessionalProgressRepository.Progress(ProfessionalGrade.GRADE_3, 10_000, true, false), progress());
    }

    @Test
    void revokeTakesOnlyUnequippedOwnershipAndKeepsGrowth() throws Exception {
        // 목적: /shkpro revoke — 장착 중인 것은 해제 경로가 맡고, 여기서는 보유만 거둔다. 재취득하면 성장이 이어진다
        assertFalse(ok(c -> repository.revokeUnequipped(c, player, LicenseType.WOODWORKING)), "보유하지 않음");
        tx(c -> repository.grant(c, player, LicenseType.WOODWORKING));
        edit("7");
        assertTrue(ok(c -> repository.revokeUnequipped(c, player, LicenseType.WOODWORKING)));
        assertEquals(new ProfessionalProgressRepository.Progress(ProfessionalGrade.GRADE_3, 7, false, false), progress());
        tx(c -> repository.grant(c, player, LicenseType.WOODWORKING));
        equip();
        assertFalse(ok(c -> repository.revokeUnequipped(c, player, LicenseType.WOODWORKING)), "장착 중");
        assertEquals(new ProfessionalProgressRepository.Progress(ProfessionalGrade.GRADE_3, 7, true, true), progress());
    }

    private java.util.Optional<ExperienceEdit.Change> edit(String text) throws Exception {
        return tx(c -> repository.editExperience(c, player, LicenseType.WOODWORKING,
                ExperienceEdit.parse(text).orElseThrow()));
    }

    @Test
    void concurrentPromotionsApplyOnce() throws Exception {
        tx(c -> repository.grant(c, player, LicenseType.WOODWORKING));
        equip();
        tx(c -> repository.addExperience(c, player, LicenseType.WOODWORKING, 10_000));
        var pool = Executors.newFixedThreadPool(4);
        var ready = new CountDownLatch(1);
        try {
            var calls = new ArrayList<Callable<Boolean>>();
            for (int i = 0; i < 4; i++) {
                calls.add(() -> {
                    ready.await(10, TimeUnit.SECONDS);
                    return ok(c -> repository.promote(c, player, LicenseType.WOODWORKING,
                            ProfessionalGrade.GRADE_3.number(), 10_000));
                });
            }
            var futures = calls.stream().map(pool::submit).toList();
            ready.countDown();
            int promoted = 0;
            for (var future : futures) {
                if (future.get(30, TimeUnit.SECONDS)) {
                    promoted++;
                }
            }
            assertEquals(1, promoted);
            assertEquals(ProfessionalGrade.PRE_GRADE_2, progress().grade());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void experienceStopsAtTheCurrentGradeRequirement() throws Exception {
        repository.limitExperience(LicenseType.WOODWORKING, java.util.Map.of(ProfessionalGrade.GRADE_3, 10));
        tx(c -> repository.grant(c, player, LicenseType.WOODWORKING));
        assertEquals(-1, (int) tx(c -> repository.grantExperience(c, player, LicenseType.WOODWORKING, 4)), "장착 전");
        equip();
        assertEquals(4, (int) tx(c -> repository.grantExperience(c, player, LicenseType.WOODWORKING, 4)));
        assertEquals(4, (int) tx(c -> repository.grantExperience(c, player, LicenseType.WOODWORKING, 4)));
        assertEquals(2, (int) tx(c -> repository.grantExperience(c, player, LicenseType.WOODWORKING, 4)), "남은 양만");
        assertEquals(0, (int) tx(c -> repository.grantExperience(c, player, LicenseType.WOODWORKING, 4)), "이미 기준");
        assertTrue(ok(c -> repository.addExperience(c, player, LicenseType.WOODWORKING, 4)), "장착 중이면 0이어도 true");
        assertEquals(10, progress().experience());
        // 승급하면 다음 등급(상한 미등록)은 제한 없이 쌓인다
        assertTrue(ok(c -> repository.promote(c, player, LicenseType.WOODWORKING, ProfessionalGrade.GRADE_3.number(), 10)));
        assertEquals(7, (int) tx(c -> repository.grantExperience(c, player, LicenseType.WOODWORKING, 7)));
    }

    @Test
    void overLimitExperienceIsClampedToTheGradeMaximumWithoutCarryOver() throws Exception {
        // 개발자 확정 2026-12-16: 기존 초과 경험치는 현재 급수 최대치로 보정, 장착 여부와 무관, 이월 없음, 반복 실행 안전
        tx(c -> repository.grant(c, player, LicenseType.WOODWORKING));
        tx(c -> {
            try (var s = c.prepareStatement("UPDATE professional_license_progress SET experience = 13 WHERE player_uuid = ?")) {
                s.setString(1, player.toString());
                return s.executeUpdate();
            }
        });
        repository.limitExperience(LicenseType.WOODWORKING, java.util.Map.of(ProfessionalGrade.GRADE_3, 10));
        var found = tx(repository::findOverLimit);
        assertEquals(1, found.size());
        assertEquals(new ProfessionalProgressRepository.OverLimit(player, LicenseType.WOODWORKING, ProfessionalGrade.GRADE_3,
                13, 10), found.get(0));
        assertTrue(ok(c -> repository.clampToLimit(c, found.get(0))));
        assertFalse(ok(c -> repository.clampToLimit(c, found.get(0))), "이미 보정된 행은 다시 바꾸지 않음");
        assertEquals(ProfessionalGrade.GRADE_3, progress().grade(), "다음 급수로 이월하지 않음");
        assertEquals(10, progress().experience());
        assertTrue(tx(repository::findOverLimit).isEmpty());
    }

    @Test
    void concurrentExperienceNeverPassesTheLimit() throws Exception {
        repository.limitExperience(LicenseType.WOODWORKING, java.util.Map.of(ProfessionalGrade.GRADE_3, 10));
        tx(c -> repository.grant(c, player, LicenseType.WOODWORKING));
        equip();
        var pool = Executors.newFixedThreadPool(4);
        var ready = new CountDownLatch(1);
        try {
            var futures = new ArrayList<java.util.concurrent.Future<Integer>>();
            for (int i = 0; i < 8; i++) {
                futures.add(pool.submit(() -> {
                    ready.await(10, TimeUnit.SECONDS);
                    return tx(c -> repository.grantExperience(c, player, LicenseType.WOODWORKING, 3));
                }));
            }
            ready.countDown();
            int total = 0;
            for (var future : futures) {
                total += future.get(30, TimeUnit.SECONDS);
            }
            assertEquals(10, total, "실제 적립량의 합 = 상한");
            assertEquals(10, progress().experience());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void lifeLicensesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> repository.owns(null, player, LicenseType.WOODCUTTING));
    }
}
