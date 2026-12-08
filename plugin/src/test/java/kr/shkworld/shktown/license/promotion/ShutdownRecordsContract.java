package kr.shkworld.shktown.license.promotion;

import kr.shkworld.shktown.economy.journal.EconomyTypes.TransactionState;
import kr.shkworld.shktown.economy.journal.InFlightTransactions;
import kr.shkworld.shktown.economy.journal.InFlightTransactions.Materials;
import kr.shkworld.shktown.economy.journal.InFlightTransactions.Stage;
import kr.shkworld.shktown.economy.recovery.ShutdownLedger;
import kr.shkworld.shktown.economy.recovery.ShutdownRecords;
import kr.shkworld.shktown.license.life.LifeLicenseRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static kr.shkworld.shktown.economy.recovery.ShutdownRecords.AFTER_MATERIALS;
import static kr.shkworld.shktown.economy.recovery.ShutdownRecords.BEFORE_MATERIALS;
import static kr.shkworld.shktown.economy.recovery.ShutdownRecords.MATERIALS_UNCERTAIN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S9 H1·D1: 종료 기록을 다음 시작 때 거래 기록에 반영한다. 재료 상태별 보류 사유, 종료·반영된 거래 건너뜀(멱등),
 * 이미 보류된 거래는 사유 유지, 읽을 수 없는 기록은 아무것도 쓰지 않고 파일을 남김. 환불·취소·승급은 하지 않는다.
 * H2와 MySQL 8.4에서 같은 테스트를 실행한다.
 */
abstract class ShutdownRecordsContract extends PromotionFixture {
    @TempDir
    Path folder;
    ShutdownLedger ledger;
    ShutdownRecords records;

    @BeforeEach
    void setUpRecords() {
        ledger = new ShutdownLedger(folder.resolve("shutdown-records"));
        records = new ShutdownRecords(db, journal, ledger, clock);
    }

    /** 지금 진행 중인 거래를 종료 기록으로 남긴다 (onDisable과 같은 방식). */
    void shutdown() throws Exception {
        ledger.write(clock.instant(), inFlight.snapshot());
    }

    ShutdownRecords.Report importAll() throws Exception {
        return records.importAll();
    }

    @Test
    void stagesBecomeHoldReasonsByMaterialState() throws Exception {
        payments.next = debited();
        var beforeSettle = started(start(request(player)));
        var taken = started(start(request(newPlayer(7, 120))));
        service.settle(taken, new FakeInventory());
        var unsaved = started(start(request(newPlayer(7, 120))));
        var inventory = new FakeInventory();
        inventory.saveFailure = new IllegalStateException("저장 실패");
        service.settle(unsaved, inventory);
        shutdown();

        var report = importAll();

        assertEquals(new ShutdownRecords.Report(1, 3, 0, 0, 0, List.of()), report);
        assertHeld(beforeSettle.txId(), BEFORE_MATERIALS, List.of("INTENT", ShutdownRecords.EVENT));
        assertHeld(taken.txId(), AFTER_MATERIALS, List.of("INTENT", ShutdownRecords.EVENT));
        assertHeld(unsaved.txId(), MATERIALS_UNCERTAIN, List.of("INTENT", ShutdownRecords.EVENT));
        var note = events(taken.txId()).get(1).note();
        assertTrue(note.contains("단계=SETTLED") && note.contains("재료=TAKEN"), note);
        assertEquals(List.of(), ledger.files(), "모두 반영하면 기록 파일을 지움");
        assertEquals(new LifeLicenseRepository.Progress(7, 120), progress(player), "승급하지 않음");
        assertEquals(3, payments.debits.size(), "추가 출금·환불 없음");
    }

    @Test
    void reimportIsIdempotentAndClosedTransactionsAreSkipped() throws Exception {
        payments.next = debited();
        var pending = started(start(request(player)));
        var done = started(start(request(newPlayer(7, 120))));
        shutdown();
        finish(done, new FakeInventory());

        assertEquals(new ShutdownRecords.Report(1, 1, 0, 1, 0, List.of()), importAll());
        shutdown(); // 같은 거래가 다시 기록된 경우 (예: 반영 직후 다시 종료)
        assertEquals(new ShutdownRecords.Report(1, 0, 0, 1, 0, List.of()), importAll());

        assertHeld(pending.txId(), BEFORE_MATERIALS, List.of("INTENT", ShutdownRecords.EVENT));
        assertEquals(TransactionState.CONFIRMED, row(done.txId()).state(), "종료된 거래는 그대로");
        assertEquals(List.of("INTENT", "DEBIT_RESULT", "MATERIALS_TAKEN", "PROMOTED"), eventTypes(done.txId()));
    }

    @Test
    void alreadyHeldKeepsReasonAndGetsEventOnly() throws Exception {
        payments.next = debited();
        var started = started(start(request(player)));
        var inventory = new FakeInventory();
        inventory.has = false;
        var settlement = service.settle(started, inventory);
        shutdown();
        record(started, settlement); // ③이 종료 직전에 커밋됨: MATERIALS_MISSING 보류

        assertEquals(new ShutdownRecords.Report(1, 0, 1, 0, 0, List.of()), importAll());

        assertHeld(started.txId(), PromotionService.MATERIALS_MISSING,
                List.of("INTENT", "DEBIT_RESULT", "HELD", ShutdownRecords.EVENT));
    }

    @Test
    void missingTransactionIsReportedWithoutWriting() throws Exception {
        var unknown = UUID.randomUUID();
        ledger.write(clock.instant(), Map.of(unknown,
                new InFlightTransactions.Progress(Stage.RECORDING_INTENT, Materials.UNTOUCHED, null)));

        assertEquals(new ShutdownRecords.Report(1, 0, 0, 0, 1, List.of()), importAll());
        assertEquals(List.of(), ledger.files());
    }

    /** D1: 기록을 신뢰할 수 없으면 반영하지 않고 파일을 남긴다 (해당 거래는 기존 점검·DEC-013 수동 복구 대상). */
    @Test
    void unreadableRecordWritesNothingAndIsKept() throws Exception {
        payments.next = debited();
        var started = started(start(request(player)));
        var file = ledger.write(clock.instant(), inFlight.snapshot());
        var text = Files.readString(file, StandardCharsets.UTF_8).replace("count=1", "count=2");
        Files.writeString(file, text, StandardCharsets.UTF_8);

        var report = importAll();

        assertEquals(1, report.files());
        assertEquals(1, report.failures().size(), report.toString());
        assertEquals(0, report.held());
        assertEquals(List.of(file), ledger.files(), "파일 유지");
        var row = row(started.txId());
        assertEquals(null, row.holdReason());
        assertEquals(List.of("INTENT"), eventTypes(started.txId()), "아무것도 쓰지 않음");
    }
}
