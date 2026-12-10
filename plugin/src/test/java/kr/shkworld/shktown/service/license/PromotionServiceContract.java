package kr.shkworld.shktown.service.license;

import kr.shkworld.shktown.persistence.economy.EconomySchema;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository;
import kr.shkworld.shktown.core.economy.EconomyTypes.EventRow;
import kr.shkworld.shktown.core.economy.EconomyTypes.Outcome;
import kr.shkworld.shktown.core.economy.EconomyTypes.ReceiptState;
import kr.shkworld.shktown.core.economy.EconomyTypes.TransactionRow;
import kr.shkworld.shktown.core.economy.EconomyTypes.TransactionState;
import kr.shkworld.shktown.core.economy.InFlightTransactions;
import kr.shkworld.shktown.core.economy.InFlightTransactions.Materials;
import kr.shkworld.shktown.core.economy.InFlightTransactions.Stage;
import kr.shkworld.shktown.core.economy.ReceiptPayments;
import kr.shkworld.shktown.core.economy.ReceiptPayments.DebitOutcome;
import kr.shkworld.shktown.core.economy.ReceiptPayments.DebitResult;
import kr.shkworld.shktown.core.economy.ReceiptPayments.ReceiptLookup;
import kr.shkworld.shktown.core.economy.ReceiptPayments.ReceiptReference;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.license.ProfessionalGrade;
import kr.shkworld.shktown.persistence.license.ProfessionalProgressRepository;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.persistence.license.LifeLicenseSchema;
import kr.shkworld.shktown.service.license.PromotionService.Request;
import kr.shkworld.shktown.service.license.PromotionService.Result;
import kr.shkworld.shktown.service.license.PromotionService.Start;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** 승급 서비스 시나리오. H2와 MySQL 8.4에서 같은 테스트를 실행한다. 가짜 결제·가짜 인벤토리를 쓴다. */
abstract class PromotionServiceContract extends PromotionFixture {

    /** 공통 보호 장치: 출금 전에 등록되고 ③이 끝나야(성공·실패) 해제된다. 중복 요청은 등록을 남기지 않는다. */
    @Test
    void inFlightRegistrationCoversDebitUntilRecordEnds() throws Exception {
        payments.next = debited();
        var started = started(start(request(player)));
        assertTrue(inFlight.contains(started.txId()), "출금 후 ③ 전에는 진행 중");

        var duplicate = start(request(player));
        assertInstanceOf(Start.Duplicate.class, duplicate);

        finish(started, new FakeInventory());
        assertFalse(inFlight.contains(started.txId()));

        var other = newPlayer(7, 120);
        var failing = started(start(request(other)));
        var settlement = service.settle(failing, new FakeInventory());
        sql("INSERT INTO economy_transaction_events (tx_id, seq, event_type, actor_type, outcome, created_at)"
                + " VALUES ('" + failing.txId() + "', 4, 'PLANTED', 'SYSTEM', 'INFO', '2026-12-08 00:00:00')");
        assertThrows(SQLException.class, () -> record(failing, settlement));
        assertFalse(inFlight.contains(failing.txId()), "③ 실패 후에도 해제 (이후 점검·관리자 판단)");
    }

    /**
     * S9 H1: 종료 기록의 근거가 되는 단계·재료 상태. 재료는 ②에서 차감을 시작할 때부터 불확실(UNCERTAIN)로 보고,
     * 차감·저장을 마치면 TAKEN, 차감을 시도하지 않은 정산은 UNTOUCHED다. ②가 도중에 예외로 끝나도 UNCERTAIN이 남는다.
     */
    @Test
    void progressTracksStageAndMaterialsForShutdownRecord() throws Exception {
        payments.next = debited();
        var started = started(start(request(player)));
        assertEquals(new InFlightTransactions.Progress(Stage.DEBIT_RETURNED, Materials.UNTOUCHED, "DEBITED"),
                inFlight.snapshot().get(started.txId()));

        var settlement = service.settle(started, new FakeInventory());
        var settled = inFlight.snapshot().get(started.txId());
        assertEquals(Stage.SETTLED, settled.stage());
        assertEquals(Materials.TAKEN, settled.materials());
        record(started, settlement);
        assertFalse(inFlight.contains(started.txId()));

        var missing = started(start(request(newPlayer(7, 120))));
        var inventory = new FakeInventory();
        inventory.has = false;
        service.settle(missing, inventory);
        assertEquals(Materials.UNTOUCHED, inFlight.snapshot().get(missing.txId()).materials(), "재료 부족: 차감 시도 없음");

        var unsaved = started(start(request(newPlayer(7, 120))));
        inventory = new FakeInventory();
        inventory.saveFailure = new IllegalStateException("저장 실패");
        service.settle(unsaved, inventory);
        assertEquals(Materials.UNCERTAIN, inFlight.snapshot().get(unsaved.txId()).materials(), "저장 실패: 불확실");

        var crashed = started(start(request(newPlayer(7, 120))));
        var exploding = new FakeInventory();
        exploding.takeError = new AssertionError("차감 도중 오류");
        assertThrows(AssertionError.class, () -> service.settle(crashed, exploding));
        assertEquals(new InFlightTransactions.Progress(Stage.SETTLING, Materials.UNCERTAIN, "DEBITED"),
                inFlight.snapshot().get(crashed.txId()), "② 도중 중단: 차감 여부 불확실");
    }

    /** S7: 채광 승급도 같은 흐름이며 채광 라이선스만 바꾼다. 진행 중인 벌목 승급이 채광 승급을 막지 않는다 (scope가 다름). */
    @Test
    void miningPromotionUsesItsOwnLicenseAndScope() throws Exception {
        JdbcTransaction.run(db, c -> {
            licenses.grantIfMissing(c, player, LicenseType.MINING, 9, 2500);
            return null;
        });
        payments.next = debited();
        var woodInProgress = started(start(request(player)));

        var mining = started(start(new Request(player, LicenseType.MINING, 9, 2500, new BigDecimal("50000"), "money",
                Map.of("shktown:mining_coal", 20))));
        assertEquals("mining:9", row(mining.txId()).scopeKey());
        assertEquals("woodcutting:7", row(woodInProgress.txId()).scopeKey());
        assertEquals(Result.PROMOTED, finish(mining, new FakeInventory()));

        try (var c = db.getConnection()) {
            assertEquals(new LifeLicenseRepository.Progress(8, 0),
                    licenses.findProgress(c, player, LicenseType.MINING).orElseThrow());
        }
        assertEquals(new LifeLicenseRepository.Progress(7, 120), progress(player), "벌목 라이선스는 그대로");
        assertEquals(Result.PROMOTED, finish(woodInProgress, new FakeInventory()));
        assertEquals(new LifeLicenseRepository.Progress(6, 0), progress(player));
    }

    @Test
    void debitedAndMaterialsTakenPromotesAtomically() throws Exception {
        payments.next = debited();
        var inventory = new FakeInventory();

        var started = started(start(request(player)));
        assertEquals(Result.PROMOTED, finish(started, inventory));

        assertEquals(new LifeLicenseRepository.Progress(6, 0), progress(player));
        assertEquals(1, inventory.takes);
        assertEquals(1, inventory.saves, "차감 직후 저장");
        assertEquals(List.of(ReceiptReference.of(started.txId())), payments.debits, "거래 ID = 영수증 reference");
        assertEquals(TransactionState.CONFIRMED, row(started.txId()).state());
        assertEquals(List.of("INTENT", "DEBIT_RESULT", "MATERIALS_TAKEN", "PROMOTED"), eventTypes(started.txId()));
        assertEquals(ReceiptState.DEBITED, events(started.txId()).get(1).receiptState());
    }

    /** 결정 2·3: 출금 안 됨이 관측됐거나 호출하지 않았으면 취소. 재료는 건드리지 않고, 같은 승급을 다시 요청할 수 있다. */
    @Test
    void notDebitedOrNotAttemptedCancelsWithoutTouchingMaterials() throws Exception {
        for (var outcome : List.of(DebitOutcome.NOT_DEBITED, DebitOutcome.NOT_ATTEMPTED)) {
            var id = newPlayer(7, 120);
            payments.next = new DebitResult(outcome, outcome == DebitOutcome.NOT_DEBITED ? ReceiptState.MISSING : null, "test");
            var inventory = new FakeInventory();

            var started = started(start(request(id)));
            assertEquals(Result.CANCELLED, finish(started, inventory), outcome.name());

            assertEquals(0, inventory.takes + inventory.saves, outcome + ": 재료·저장 호출 없음");
            assertEquals(new LifeLicenseRepository.Progress(7, 120), progress(id));
            assertEquals(TransactionState.CANCELLED, row(started.txId()).state());
            assertEquals(List.of("INTENT", "DEBIT_RESULT"), eventTypes(started.txId()));
            assertEquals(Outcome.FAILED, events(started.txId()).get(1).outcome());
            assertInstanceOf(Start.Started.class, start(request(id)), "취소된 승급은 다시 요청 가능");
        }
    }

    @Test
    void unknownDebitIsHeldWithoutTouchingMaterials() throws Exception {
        payments.next = new DebitResult(DebitOutcome.UNKNOWN, ReceiptState.UNAVAILABLE, "debit=false, receipt=UNAVAILABLE");
        var inventory = new FakeInventory();

        var started = started(start(request(player)));
        assertEquals(Result.HELD, finish(started, inventory));

        assertEquals(0, inventory.takes);
        assertHeld(started.txId(), PromotionService.RECEIPT_UNKNOWN, List.of("INTENT", "DEBIT_RESULT", "HELD"));
        assertEquals(new LifeLicenseRepository.Progress(7, 120), progress(player));
    }

    /** 출금 후 재료가 사라졌거나 플레이어가 나갔으면 보류. 자동 환불은 없다 (어댑터에 환불 경로 자체가 없음). */
    @Test
    void debitedButCannotTakeMaterialsIsHeld() throws Exception {
        payments.next = debited();
        var gone = new FakeInventory();
        gone.has = false;
        var a = started(start(request(player)));
        assertEquals(Result.HELD, finish(a, gone));
        assertEquals(0, gone.takes);
        assertHeld(a.txId(), PromotionService.MATERIALS_MISSING, List.of("INTENT", "DEBIT_RESULT", "HELD"));

        var other = newPlayer(7, 120);
        var offline = new FakeInventory();
        offline.online = false;
        var b = started(start(request(other)));
        assertEquals(Result.HELD, finish(b, offline));
        assertHeld(b.txId(), PromotionService.PLAYER_OFFLINE_AFTER_DEBIT, List.of("INTENT", "DEBIT_RESULT", "HELD"));
        assertEquals(2, payments.debits.size(), "출금은 요청당 한 번뿐, 재시도 없음");
    }

    @Test
    void saveFailureAfterTakingMaterialsIsHeld() throws Exception {
        payments.next = debited();
        var inventory = new FakeInventory();
        inventory.saveFailure = new IllegalStateException("disk");

        var started = started(start(request(player)));
        assertEquals(Result.HELD, finish(started, inventory));

        assertEquals(1, inventory.takes);
        assertHeld(started.txId(), PromotionService.SAVE_FAILED, List.of("INTENT", "DEBIT_RESULT", "MATERIALS_TAKEN", "HELD"));
        assertEquals(Outcome.UNKNOWN, events(started.txId()).get(2).outcome());
        assertEquals(new LifeLicenseRepository.Progress(7, 120), progress(player), "확정하지 않음");
    }

    /** 그 사이 경험치가 바뀌어 승급 UPDATE가 0행이면 환불이 아니라 보류 (REQ-006). */
    @Test
    void promotionUpdateMissIsHeld() throws Exception {
        payments.next = debited();
        var started = started(start(request(player)));
        var settlement = service.settle(started, new FakeInventory());
        sql("UPDATE life_license_progress SET experience = 0 WHERE player_uuid = '" + player + "'");

        assertEquals(Result.HELD, record(started, settlement));
        assertHeld(started.txId(), PromotionService.PROMOTION_NOT_APPLIED,
                List.of("INTENT", "DEBIT_RESULT", "MATERIALS_TAKEN", "HELD"));
        assertEquals(new LifeLicenseRepository.Progress(7, 0), progress(player));
    }

    /** ③ 도중 실패하면 승급 UPDATE까지 전부 롤백되고 거래는 INTENT로 남는다 (DEC-007). */
    @Test
    void failureWhileRecordingRollsBackThePromotion() throws Exception {
        payments.next = debited();
        var started = started(start(request(player)));
        var settlement = service.settle(started, new FakeInventory());
        // PROMOTED 이벤트(seq 4) 자리를 미리 차지해, 승급 UPDATE 이후의 마지막 INSERT가 실패하게 한다.
        sql("INSERT INTO economy_transaction_events (tx_id, seq, event_type, actor_type, outcome, created_at)"
                + " VALUES ('" + started.txId() + "', 4, 'PLANTED', 'SYSTEM', 'INFO', '2026-12-08 00:00:00')");

        assertThrows(SQLException.class, () -> record(started, settlement));

        assertEquals(new LifeLicenseRepository.Progress(7, 120), progress(player), "승급 UPDATE도 롤백");
        var row = row(started.txId());
        assertEquals(TransactionState.INTENT, row.state());
        assertEquals(1, row.lastSeq());
    }

    /** ECONOMY-AC-020 완성: 미완료 승급이 있으면 새 요청은 출금 전에 거부된다. */
    @Test
    void duplicateRequestNeverDebitsAgain() throws Exception {
        payments.next = new DebitResult(DebitOutcome.UNKNOWN, ReceiptState.UNAVAILABLE, "x");
        var first = started(start(request(player)));
        finish(first, new FakeInventory());

        var second = start(request(player));
        assertEquals(new Start.Duplicate(java.util.Optional.of(first.txId())), second);
        assertEquals(1, payments.debits.size(), "새 출금 없음");
    }

    @Test
    void concurrentRequestsDebitOnce() throws Exception {
        payments.next = debited();
        int threads = 8;
        var barrier = new CyclicBarrier(threads);
        var pool = Executors.newFixedThreadPool(threads);
        var results = new ArrayList<Object>();
        try {
            var futures = new ArrayList<Future<Object>>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    try {
                        return start(request(player));
                    } catch (SQLException e) {
                        return e; // 데드락 등: 출금 전 거부와 같다
                    }
                }));
            }
            for (var future : futures) {
                results.add(future.get(60, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, results.stream().filter(Start.Started.class::isInstance).count(), results.toString());
        assertEquals(1, payments.debits.size(), "출금은 한 번만");
    }

    /** S12 T1: 도축 라이센스 구매는 승급과 같은 영수증·작업 기록을 쓰고 9급(XP 0)으로 발급한다. */
    @Test
    void purchaseGrantsGradeNineUnderItsOwnTransactionType() throws Exception {
        payments.next = debited();
        var started = started(start(purchase(player)));
        assertEquals("skinning:purchase", row(started.txId()).scopeKey());
        assertEquals(Result.PURCHASED, finish(started, new FakeInventory()));
        try (var c = db.getConnection()) {
            assertEquals(new LifeLicenseRepository.Progress(9, 0),
                    licenses.findProgress(c, player, LicenseType.SKINNING).orElseThrow());
        }
        assertEquals(PromotionService.PURCHASE_TX_TYPE, row(started.txId()).txType());
        assertEquals(TransactionState.CONFIRMED, row(started.txId()).state());
        assertEquals(new LifeLicenseRepository.Progress(7, 120), progress(player), "다른 라이센스는 그대로");
    }

    /** 결제 사이 다른 경로로 이미 발급됐으면 덮어쓰지 않고 보류한다 (운영자 보상). */
    @Test
    void purchaseIsHeldWhenTheLicenseAppearedMeanwhile() throws Exception {
        payments.next = debited();
        var started = started(start(purchase(player)));
        var settlement = service.settle(started, new FakeInventory());
        JdbcTransaction.run(db, c -> {
            licenses.grantIfMissing(c, player, LicenseType.SKINNING, 6, 500);
            return null;
        });
        assertEquals(Result.HELD, record(started, settlement));
        assertHeld(started.txId(), PromotionService.PURCHASE_NOT_APPLIED,
                List.of("INTENT", "DEBIT_RESULT", "MATERIALS_TAKEN", "HELD"));
        try (var c = db.getConnection()) {
            assertEquals(new LifeLicenseRepository.Progress(6, 500),
                    licenses.findProgress(c, player, LicenseType.SKINNING).orElseThrow());
        }
    }

    /** S16: 전문 라이선스 구매는 같은 거래 흐름으로 보유·3급을 만든다. 장착은 자격증 우클릭으로 따로 한다. */
    @Test
    void professionalPurchaseGrantsOwnershipAtGradeThreeWithoutEquipping() throws Exception {
        payments.next = debited();
        var started = started(start(professionalPurchase(player)));
        assertEquals("woodworking:purchase", row(started.txId()).scopeKey());
        assertEquals(Result.PURCHASED, finish(started, new FakeInventory()));
        try (var c = db.getConnection()) {
            assertEquals(new ProfessionalProgressRepository.Progress(ProfessionalGrade.GRADE_3, 0, true, false),
                    professional.find(c, player, LicenseType.WOODWORKING).orElseThrow());
        }
        assertEquals(TransactionState.CONFIRMED, row(started.txId()).state());
    }

    /** 해제 뒤 재구매하면 남아 있던 등급·경험치를 이어서 쓴다 (POLICIES-POL-018). 보유 중이면 보류한다. */
    @Test
    void professionalRepurchaseKeepsProgressAndOwnedPurchaseIsHeld() throws Exception {
        sql("INSERT INTO professional_license_progress VALUES ('" + player + "', 'woodworking', 'grade_2', 777)");
        payments.next = debited();
        var first = started(start(professionalPurchase(player)));
        assertEquals(Result.PURCHASED, finish(first, new FakeInventory()));
        try (var c = db.getConnection()) {
            assertEquals(new ProfessionalProgressRepository.Progress(ProfessionalGrade.GRADE_2, 777, true, false),
                    professional.find(c, player, LicenseType.WOODWORKING).orElseThrow());
        }
        var second = started(start(professionalPurchase(player)));
        assertEquals(Result.HELD, finish(second, new FakeInventory()));
        assertEquals(PromotionService.PURCHASE_NOT_APPLIED, row(second.txId()).holdReason());
    }

    /** 전문 승급은 등급 번호(3급=5)로 요청하고 grade_3 → pre_grade_2, 경험치 0이 된다. 조건 미달은 보류. */
    @Test
    void professionalPromotionMovesToNextGradeCode() throws Exception {
        sql("INSERT INTO player_licenses VALUES ('" + player + "', 'smelting')");
        sql("INSERT INTO professional_license_progress VALUES ('" + player + "', 'smelting', 'grade_3', 10000)");
        payments.next = debited();
        var request = new Request(player, LicenseType.SMELTING, ProfessionalGrade.GRADE_3.number(), 10_000,
                new BigDecimal("800000"), "money", LOGS);
        assertEquals(Result.PROMOTED, finish(started(start(request)), new FakeInventory()));
        try (var c = db.getConnection()) {
            assertEquals(new ProfessionalProgressRepository.Progress(ProfessionalGrade.PRE_GRADE_2, 0, true, false),
                    professional.find(c, player, LicenseType.SMELTING).orElseThrow());
        }
        var again = new Request(player, LicenseType.SMELTING, ProfessionalGrade.PRE_GRADE_2.number(), 20_000,
                new BigDecimal("1200000"), "money", LOGS);
        assertEquals(Result.HELD, finish(started(start(again)), new FakeInventory()));
    }

    Request professionalPurchase(UUID id) {
        return new Request(id, LicenseType.WOODWORKING, ProfessionalGrade.GRADE_3.number(), 0,
                new BigDecimal("400000"), "money", LOGS, PromotionService.Kind.PURCHASE);
    }

    final ProfessionalProgressRepository professional = new ProfessionalProgressRepository();

    Request purchase(UUID id) {
        return new Request(id, LicenseType.SKINNING, 9, 0, new BigDecimal("1200000"), "money", LOGS,
                PromotionService.Kind.PURCHASE);
    }
}
