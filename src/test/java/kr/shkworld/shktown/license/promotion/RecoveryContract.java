package kr.shkworld.shktown.license.promotion;

import kr.shkworld.shktown.economy.journal.EconomyTypes.ActorType;
import kr.shkworld.shktown.economy.journal.EconomyTypes.Change;
import kr.shkworld.shktown.economy.journal.EconomyTypes.Event;
import kr.shkworld.shktown.economy.journal.EconomyTypes.NewTransaction;
import kr.shkworld.shktown.economy.journal.EconomyTypes.Outcome;
import kr.shkworld.shktown.economy.journal.EconomyTypes.ReceiptState;
import kr.shkworld.shktown.economy.journal.EconomyTypes.TransactionState;
import kr.shkworld.shktown.economy.payment.ReceiptPayments.DebitOutcome;
import kr.shkworld.shktown.economy.payment.ReceiptPayments.DebitResult;
import kr.shkworld.shktown.economy.recovery.Actor;
import kr.shkworld.shktown.economy.recovery.Actor.Capability;
import kr.shkworld.shktown.economy.recovery.TransactionRecoveryService;
import kr.shkworld.shktown.economy.recovery.TransactionRecoveryService.Resolution;
import kr.shkworld.shktown.license.life.LifeLicenseRepository;
import kr.shkworld.shktown.license.promotion.PromotionService.Result;
import kr.shkworld.shktown.license.promotion.PromotionService.Start;
import kr.shkworld.shktown.platform.db.JdbcTransaction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S5: 자동 점검(T5)·관리자 취소(T6)·관리자 승급 확정(T7)과, S4 진행 중 거래와의 경합 (economy.md 8.7).
 * H2와 MySQL 8.4에서 같은 시나리오를 실행한다.
 */
abstract class RecoveryContract extends PromotionFixture {
    static final Duration ELEVEN_MINUTES = Duration.ofMinutes(11);

    final Actor admin = Actor.admin(UUID.randomUUID(), EnumSet.allOf(Capability.class));
    TransactionRecoveryService recovery;
    PromotionRecovery promotions;

    @BeforeEach
    void setUpRecovery() {
        recovery = new TransactionRecoveryService(db, journal, payments, inFlight, clock);
        promotions = new PromotionRecovery(db, recovery, licenses);
    }

    // ---- S9 D2: 검증되지 않은 MeowEco 버전의 제한 모드 ----

    /**
     * 조회(pending·inspect)는 되지만 영수증 판정에 기대는 상태 변경은 모두 거부한다: 자동 점검(MISSING이어도 취소하지
     * 않음), 관리자 취소(compensated 명시 포함), 승급 확정. 아무것도 쓰지 않는다.
     */
    @Test
    void unverifiedProviderAllowsOnlyInspection() throws Exception {
        var restricted = new TransactionRecoveryService(db, journal, payments, inFlight, clock, false);
        var restrictedPromotions = new PromotionRecovery(db, restricted, licenses);
        payments.next = notDebited();
        var stale = staleIntent();
        payments.next = debited();
        var held = started(start(request(newPlayer(7, 120))));
        var inventory = new FakeInventory();
        inventory.has = false;
        finish(held, inventory);
        clock.advance(ELEVEN_MINUTES);

        var report = restricted.sweep();
        var cancel = restricted.cancel(admin, stale, true, "보정 완료");
        var cancelHeld = restricted.cancel(admin, held.txId(), true, "보정 완료");
        var promote = restrictedPromotions.promote(admin, held.txId(), true, "재료 확인");

        assertTrue(report.skipped(), report.toString());
        for (var resolution : List.of(cancel, cancelHeld, promote)) {
            assertEquals(new Resolution.Refused(TransactionRecoveryService.UNVERIFIED), resolution);
        }
        assertEquals(List.of("INTENT"), eventTypes(stale), "점검·취소가 아무것도 쓰지 않음");
        assertHeld(held.txId(), PromotionService.MATERIALS_MISSING, List.of("INTENT", "DEBIT_RESULT", "HELD"));
        assertEquals(new LifeLicenseRepository.Progress(7, 120), progress(held.request().playerId()));
        assertEquals(2, restricted.pending(admin, 10).size(), "조회는 허용");
        assertTrue(restricted.inspect(admin, held.txId()).isPresent());
        assertFalse(restricted.receiptsVerified());
    }

    /** 오래된 INTENT 거래 (① 출금 안 됨 결과를 기록하지 못한 채 남은 상태). */
    private UUID staleIntent() throws Exception {
        var started = started(start(request(player)));
        inFlight.release(started.txId());
        return started.txId();
    }

    // ---- 진행 중 거래 보호 (공통 보호 장치, 경합 회귀) ----

    /** 핵심 경합: 출금 호출이 끝나지 않은 동안 10분이 지나도, 영수증이 아직 MISSING이어도 점검·관리자가 닫지 않는다. */
    @Test
    void debitInProgressIsNeverCancelledEvenWhenStaleAndMissing() throws Exception {
        payments.next = debited();
        payments.blockDebits();
        var running = CompletableFuture.supplyAsync(() -> {
            try {
                return start(request(player));
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        });
        payments.awaitDebitEntered();
        var tx = payments.debits.getFirst();
        var txId = UUID.fromString(tx.value());
        clock.advance(ELEVEN_MINUTES);

        var report = recovery.sweep();
        var cancel = recovery.cancel(admin, txId, true, "테스트");
        var promote = promotions.promote(admin, txId, true, "테스트");

        assertEquals(1, report.inFlight(), report.toString());
        assertEquals(0, report.cancelled() + report.held());
        assertInstanceOf(Resolution.Refused.class, cancel);
        assertInstanceOf(Resolution.Refused.class, promote);
        assertEquals(TransactionState.INTENT, row(txId).state());
        assertNull(row(txId).holdReason());
        assertEquals(List.of("INTENT"), eventTypes(txId));

        payments.releaseDebits();
        var started = started(running.get(30, TimeUnit.SECONDS));
        assertEquals(Result.PROMOTED, finish(started, new FakeInventory()), "출금이 끝나면 정상 흐름이 그대로 확정");
        assertFalse(inFlight.contains(txId), "기록이 끝나면 보호 해제");
    }

    /** 출금은 끝났지만 ③ 기록 전(메인 스레드 처리 대기)인 거래도 보호된다. */
    @Test
    void startedButNotYetRecordedIsProtected() throws Exception {
        payments.next = notDebited();
        var started = started(start(request(player)));
        clock.advance(ELEVEN_MINUTES);

        var report = recovery.sweep();

        assertEquals(1, report.inFlight());
        assertEquals(List.of("INTENT"), eventTypes(started.txId()));
        assertEquals(Result.CANCELLED, finish(started, new FakeInventory()), "정상 흐름의 ③이 0행으로 실패하지 않는다");
    }

    /** ③이 실패하면 보호가 풀리고, 점검은 영수증 DEBITED를 보고 취소가 아니라 보류한다 (재료가 차감됐을 수 있음). */
    @Test
    void afterRecordFailureSweepHoldsInsteadOfCancelling() throws Exception {
        payments.next = debited();
        var started = started(start(request(player)));
        var inventory = new FakeInventory();
        var settlement = service.settle(started, inventory);
        sql("ALTER TABLE economy_transaction_events RENAME TO economy_transaction_events_x");
        try {
            assertThrows(SQLException.class, () -> record(started, settlement));
        } finally {
            sql("ALTER TABLE economy_transaction_events_x RENAME TO economy_transaction_events");
        }
        var tx = started.txId();
        assertFalse(inFlight.contains(tx));
        assertEquals(List.of("INTENT"), eventTypes(tx), "③ 전체 롤백: 재료 차감 기록이 남지 않았다");
        assertEquals(1, inventory.takes, "그러나 재료는 실제로 차감됐다");
        clock.advance(ELEVEN_MINUTES);

        recovery.sweep();

        assertHeld(tx, "STALE_RECEIPT_DEBITED", List.of("INTENT", "HELD"));
        var cancel = recovery.cancel(admin, tx, false, "보정 없이 취소 시도");
        assertInstanceOf(Resolution.Refused.class, cancel, "돈·재료가 움직였을 수 있으면 compensated 필수");
        assertInstanceOf(Resolution.Done.class, promotions.promote(admin, tx, true, "인벤토리에서 차감 확인"));
        assertEquals(new LifeLicenseRepository.Progress(6, 0), progress(player));
    }

    // ---- 자동 점검 T5 (DEC-011) ----

    @Test
    void sweepCancelsCrashedIntentOnlyWhenReceiptIsMissing() throws Exception {
        var tx = crashedAfterIntent(player);
        clock.advance(ELEVEN_MINUTES);

        var report = recovery.sweep();

        assertEquals(1, report.cancelled(), report.toString());
        assertEquals(TransactionState.CANCELLED, row(tx).state());
        assertEquals(List.of("INTENT", "AUTO_CANCEL"), eventTypes(tx));
        assertEquals(ReceiptState.MISSING, events(tx).get(1).receiptState());
        assertEquals(new LifeLicenseRepository.Progress(7, 120), progress(player));
        payments.next = notDebited();
        assertInstanceOf(Start.Started.class, start(request(player)), "취소 후 같은 승급 재요청 가능");
    }

    @Test
    void sweepHoldsWhenReceiptShowsDebitOrCannotBeRead() throws Exception {
        var debited = crashedAfterIntent(player);
        payments.setReceipt(debited, ReceiptState.DEBITED);
        var other = newPlayer(7, 120);
        var unreadable = crashedAfterIntent(other);
        payments.setReceipt(unreadable, ReceiptState.UNAVAILABLE);
        clock.advance(ELEVEN_MINUTES);

        recovery.sweep();

        assertHeld(debited, "STALE_RECEIPT_DEBITED", List.of("INTENT", "HELD"));
        assertHeld(unreadable, "STALE_RECEIPT_UNAVAILABLE", List.of("INTENT", "HELD"));
    }

    @Test
    void sweepHoldsWhenResultEventsExistEvenIfReceiptMissing() throws Exception {
        var tx = crashedAfterIntent(player);
        JdbcTransaction.run(db, c -> journal.transition(c, tx, 1, new Change.Append(),
                Event.system("DEBIT_RESULT", Outcome.UNKNOWN, ReceiptState.UNAVAILABLE, "x"), clock.instant()));
        clock.advance(ELEVEN_MINUTES);

        recovery.sweep();

        assertHeld(tx, TransactionRecoveryService.STALE_WITH_RESULTS, List.of("INTENT", "DEBIT_RESULT", "HELD"));
    }

    @Test
    void sweepLeavesFreshHeldAndClosedTransactionsAlone() throws Exception {
        var fresh = crashedAfterIntent(player);
        clock.advance(Duration.ofMinutes(9));
        assertEquals(0, recovery.sweep().examined(), "10분 미만은 대상 아님");
        assertEquals(List.of("INTENT"), eventTypes(fresh));

        var other = newPlayer(7, 120);
        var held = heldUnknown(other);
        clock.advance(ELEVEN_MINUTES);
        recovery.sweep();
        assertEquals(PromotionService.RECEIPT_UNKNOWN, row(held).holdReason(), "이미 보류된 거래는 점검이 바꾸지 않음");
    }

    @Test
    void sweepDoesNothingWhileProviderIsUnavailable() throws Exception {
        var tx = crashedAfterIntent(player);
        clock.advance(ELEVEN_MINUTES);
        payments.available = false;

        var report = recovery.sweep();

        assertTrue(report.skipped());
        assertEquals(List.of("INTENT"), eventTypes(tx));
        assertNull(row(tx).holdReason());
    }

    // ---- 관리자 취소 T6 (AC-017, 018, 021) ----

    @Test
    void permissionsAreCheckedInsideTheService() throws Exception {
        var tx = heldUnknown(player);
        var nobody = Actor.admin(UUID.randomUUID(), Set.of());
        var resolver = Actor.admin(UUID.randomUUID(), EnumSet.of(Capability.RESOLVE));

        assertThrows(SecurityException.class, () -> recovery.pending(nobody, 10));
        assertThrows(SecurityException.class, () -> recovery.inspect(nobody, tx));
        assertInstanceOf(Resolution.Refused.class, recovery.cancel(nobody, tx, true, "x"));
        assertInstanceOf(Resolution.Refused.class, promotions.promote(resolver, tx, true, "x"), "RESOLVE만으로는 승급 확정 불가");
        assertEquals(3, row(tx).lastSeq(), "상태·이벤트 불변");
    }

    /** 결과 불명으로 보류됐지만 출금·재료 흔적이 전혀 없고 지금 MISSING이면 보정 명시 없이 취소할 수 있다. */
    @Test
    void cancelWithoutCompensationOnlyWhenNothingCouldHaveMoved() throws Exception {
        var tx = heldUnknown(player);

        var result = recovery.cancel(admin, tx, false, "MeowEco 감사에 출금 없음 확인");

        var done = assertInstanceOf(Resolution.Done.class, result);
        assertEquals(TransactionState.CANCELLED, done.after().state());
        var last = events(tx).getLast();
        assertEquals("ADMIN_CANCEL", last.eventType());
        assertEquals(ActorType.ADMIN, last.actorType());
        assertEquals(admin.id(), last.actorId());
        assertTrue(last.note().contains("MeowEco 감사에 출금 없음 확인"));
        assertEquals(new LifeLicenseRepository.Progress(7, 120), progress(player), "라이선스 불변");
    }

    /** 영수증이 REFUNDED여도 재료는 차감됐을 수 있다 → compensated 필수. */
    @Test
    void refundedReceiptStillRequiresCompensationBecauseMaterialsMayBeGone() throws Exception {
        var tx = heldAfterSaveFailure(player);
        payments.setReceipt(tx, ReceiptState.REFUNDED);

        assertInstanceOf(Resolution.Refused.class, recovery.cancel(admin, tx, false, "환불함"));
        assertInstanceOf(Resolution.Done.class, recovery.cancel(admin, tx, true, "환불 + 재료 지급함"));
        assertTrue(events(tx).getLast().note().contains("compensated=true"));
    }

    /** 과거에 출금(DEBITED)을 관측했는데 지금 MISSING이면 영수증 불일치: compensated 필수, 불일치를 기록한다. */
    @Test
    void receiptDisappearanceIsTreatedAsPossibleMovement() throws Exception {
        payments.next = debited();
        var gone = new FakeInventory();
        gone.has = false;
        var started = started(start(request(player)));
        assertEquals(Result.HELD, finish(started, gone));
        payments.receipts.clear();

        assertInstanceOf(Resolution.Refused.class, recovery.cancel(admin, started.txId(), false, "x"));
        assertInstanceOf(Resolution.Done.class, recovery.cancel(admin, started.txId(), true, "확인 후 보정"));
        assertTrue(events(started.txId()).getLast().note().contains("불일치"));
    }

    /** 재료 차감 기록만 있고 출금 관측이 없는 이력(기록 일부 누락 등)도 재료가 움직였을 수 있다고 본다. */
    @Test
    void materialsRecordAloneRequiresCompensation() throws Exception {
        var tx = crashedAfterIntent(player);
        JdbcTransaction.run(db, c -> journal.transition(c, tx, 1, new Change.Append(),
                Event.system("MATERIALS_TAKEN", Outcome.UNKNOWN, null, "x"), clock.instant())
                && journal.transition(c, tx, 2, new Change.Hold("TEST"),
                Event.system("HELD", Outcome.UNKNOWN, null, "x"), clock.instant()));

        assertInstanceOf(Resolution.Refused.class, recovery.cancel(admin, tx, false, "영수증 MISSING이니 취소"));
        assertInstanceOf(Resolution.Done.class, recovery.cancel(admin, tx, true, "재료 지급함"));
    }

    @Test
    void cancelRefusalsLeaveEverythingUnchanged() throws Exception {
        var held = heldUnknown(player);
        assertInstanceOf(Resolution.Refused.class, recovery.cancel(admin, held, true, "  "), "사유 필수");
        payments.available = false;
        assertInstanceOf(Resolution.Refused.class, recovery.cancel(admin, held, true, "x"), "조회 불가면 compensated여도 거부");
        payments.available = true;
        assertEquals(3, row(held).lastSeq());

        var other = newPlayer(7, 120);
        var fresh = crashedAfterIntent(other);
        assertInstanceOf(Resolution.Refused.class, recovery.cancel(admin, fresh, false, "x"), "보류 아님·10분 미만");

        assertInstanceOf(Resolution.Done.class, recovery.cancel(admin, held, false, "x"));
        assertInstanceOf(Resolution.Refused.class, recovery.cancel(admin, held, false, "x"), "종료된 거래");
    }

    /** AC-019: 두 운영진이 같은 거래를 동시에 해소해도 한 번만 성공하고 복구 이벤트는 하나다. */
    @Test
    void concurrentResolutionsSucceedOnce() throws Exception {
        var tx = heldUnknown(player);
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
                        return recovery.cancel(admin, tx, false, "동시 해소");
                    } catch (SQLException e) {
                        return e; // 잠금 충돌 등: 해소되지 않음과 같다
                    }
                }));
            }
            for (var future : futures) {
                results.add(future.get(60, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, results.stream().filter(Resolution.Done.class::isInstance).count(), results.toString());
        assertEquals(1, eventTypes(tx).stream().filter("ADMIN_CANCEL"::equals).count());
    }

    // ---- 관리자 승급 확정 T7 (AC-021) ----

    @Test
    void promoteConfirmsAtomicallyWithTheSameUpdateAsTheNormalPath() throws Exception {
        var tx = heldAfterSaveFailure(player);
        assertInstanceOf(Resolution.Refused.class, promotions.promote(admin, tx, false, "x"), "materials_settled 필수");

        var done = assertInstanceOf(Resolution.Done.class, promotions.promote(admin, tx, true, "차감 확인"));

        assertEquals(TransactionState.CONFIRMED, done.after().state());
        assertEquals("ADMIN_PROMOTE", events(tx).getLast().eventType());
        assertEquals(new LifeLicenseRepository.Progress(6, 0), progress(player));
    }

    @Test
    void promoteIsRefusedWithoutDebitAndRolledBackWhenConditionsFail() throws Exception {
        var notDebited = heldUnknown(player);
        assertInstanceOf(Resolution.Refused.class, promotions.promote(admin, notDebited, true, "x"), "영수증 MISSING");

        var other = newPlayer(7, 120);
        var tx = heldAfterSaveFailure(other);
        sql("UPDATE life_license_progress SET experience = 50 WHERE player_uuid = '" + other + "'");
        var seq = row(tx).lastSeq();

        assertInstanceOf(Resolution.Refused.class, promotions.promote(admin, tx, true, "x"));

        assertEquals(new LifeLicenseRepository.Progress(7, 50), progress(other), "승급 UPDATE 0행, 라이선스 불변");
        assertEquals(TransactionState.INTENT, row(tx).state());
        assertEquals(seq, row(tx).lastSeq(), "이벤트도 추가되지 않음");
    }

    // ---- helpers ----

    /** 이전 프로세스가 ① 직후 죽은 상태: 이 프로세스의 진행 중 목록에 없다. */
    UUID crashedAfterIntent(UUID id) throws SQLException {
        var tx = UUID.randomUUID();
        var request = request(id);
        JdbcTransaction.run(db, c -> journal.begin(c, new NewTransaction(tx, PromotionService.TX_TYPE, id,
                request.scopeKey(), request.currency(), request.price(), PromotionService.params(request)),
                new Event("INTENT", ActorType.PLAYER, id, Outcome.OK, null, null, null, null), clock.instant()));
        return tx;
    }

    /** 출금 결과 불명으로 보류된 거래. 가짜 영수증은 MISSING. */
    UUID heldUnknown(UUID id) throws SQLException {
        payments.next = new DebitResult(DebitOutcome.UNKNOWN, ReceiptState.UNAVAILABLE, "debit=false, receipt=UNAVAILABLE");
        var started = started(start(request(id)));
        assertEquals(Result.HELD, finish(started, new FakeInventory()));
        return started.txId();
    }

    /** 출금 확인·재료 차감 후 저장 실패로 보류된 거래. 영수증 DEBITED. */
    UUID heldAfterSaveFailure(UUID id) throws SQLException {
        payments.next = debited();
        var inventory = new FakeInventory();
        inventory.saveFailure = new IllegalStateException("disk");
        var started = started(start(request(id)));
        assertEquals(Result.HELD, finish(started, inventory));
        return started.txId();
    }
}
