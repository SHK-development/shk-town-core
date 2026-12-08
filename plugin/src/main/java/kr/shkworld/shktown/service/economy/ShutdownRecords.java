package kr.shkworld.shktown.service.economy;

import kr.shkworld.shktown.persistence.economy.ShutdownLedger;

import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository;
import kr.shkworld.shktown.core.economy.EconomyTypes.Change;
import kr.shkworld.shktown.core.economy.EconomyTypes.Event;
import kr.shkworld.shktown.core.economy.EconomyTypes.Outcome;
import kr.shkworld.shktown.core.economy.InFlightTransactions.Materials;
import kr.shkworld.shktown.persistence.JdbcTransaction;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

/**
 * 다음 시작 때 종료 기록({@link ShutdownLedger})을 거래 기록에 반영한다 (S9 H1·D1, operations.md).
 * Core DB 준비 직후, 자동 점검보다 먼저 비동기 스레드에서 실행한다. MeowEco를 부르지 않는다.
 *
 * <p>미완료(INTENT) 거래마다 이벤트 {@value #EVENT}(단계·재료 상태)를 남기고, 보류 전이면 재료 상태에 따라 보류한다:
 * {@value #BEFORE_MATERIALS} / {@value #AFTER_MATERIALS} / {@value #MATERIALS_UNCERTAIN}. 이미 보류된 거래는 사유를
 * 바꾸지 않고 이벤트만 더한다. <b>환불·취소·승급은 하지 않는다</b> — 해소는 관리자가 {@code /shktx}로 한다.
 * 종료된 거래, 이미 반영한 거래는 건너뛴다(멱등). 기록 파일을 읽을 수 없으면 아무것도 쓰지 않고 파일을 남긴다.
 */
public final class ShutdownRecords {
    public static final String EVENT = "SHUTDOWN_RECORD";
    public static final String BEFORE_MATERIALS = "SHUTDOWN_BEFORE_MATERIALS";
    public static final String AFTER_MATERIALS = "SHUTDOWN_AFTER_MATERIALS";
    public static final String MATERIALS_UNCERTAIN = "SHUTDOWN_MATERIALS_UNCERTAIN";

    /** 기록 항목 하나의 반영 결과. */
    public enum Applied {
        /** 보류로 바꿈. */
        HELD,
        /** 이미 보류된 거래에 이벤트만 더함. */
        ANNOTATED,
        /** 이미 종료됨 또는 이미 반영됨. */
        SKIPPED,
        /** 거래 행 없음 (의도 기록 전 종료). */
        MISSING
    }

    public record Report(int files, int held, int annotated, int skipped, int missing, List<String> failures) {
        public boolean empty() {
            return files == 0 && failures.isEmpty();
        }
    }

    private final DataSource dataSource;
    private final EconomyTransactionRepository journal;
    private final ShutdownLedger ledger;
    private final Clock clock;

    public ShutdownRecords(DataSource dataSource, EconomyTransactionRepository journal, ShutdownLedger ledger,
                           Clock clock) {
        this.dataSource = dataSource;
        this.journal = journal;
        this.ledger = ledger;
        this.clock = clock;
    }

    /** [비동기] 남은 기록 파일을 모두 반영한다. 파일 단위로 전부 성공했을 때만 그 파일을 지운다. */
    public Report importAll() throws IOException {
        int files = 0, held = 0, annotated = 0, skipped = 0, missing = 0;
        var failures = new ArrayList<String>();
        for (var file : ledger.files()) {
            files++;
            ShutdownLedger.Record record;
            try {
                record = ledger.read(file);
            } catch (IOException unreadable) {
                // D1: 기록을 신뢰할 수 없으면 반영하지 않는다. 해당 거래는 기존 점검·수동 복구(DEC-013) 대상이다.
                failures.add(unreadable.getMessage());
                continue;
            }
            boolean complete = true;
            for (var entry : record.entries()) {
                try {
                    switch (apply(record, entry)) {
                        case HELD -> held++;
                        case ANNOTATED -> annotated++;
                        case SKIPPED -> skipped++;
                        case MISSING -> missing++;
                    }
                } catch (SQLException | RuntimeException e) {
                    complete = false;
                    failures.add("tx=" + entry.txId() + " " + e);
                }
            }
            if (complete) {
                ledger.delete(file);
            }
        }
        return new Report(files, held, annotated, skipped, missing, List.copyOf(failures));
    }

    Applied apply(ShutdownLedger.Record record, ShutdownLedger.Entry entry) throws SQLException {
        return JdbcTransaction.run(dataSource, c -> applyIn(c, record, entry));
    }

    private Applied applyIn(Connection c, ShutdownLedger.Record record, ShutdownLedger.Entry entry)
            throws SQLException {
        var row = journal.find(c, entry.txId());
        if (row.isEmpty()) {
            return Applied.MISSING;
        }
        var tx = row.get();
        if (tx.state().terminal()) {
            return Applied.SKIPPED;
        }
        for (var event : journal.events(c, entry.txId())) {
            if (EVENT.equals(event.eventType())) {
                return Applied.SKIPPED;
            }
        }
        var note = truncate("단계=" + entry.stage() + ", 재료=" + entry.materials() + ", 종료 기록 "
                + record.writtenAt() + ", " + entry.detail());
        var event = Event.system(EVENT, Outcome.UNKNOWN, null, note);
        boolean alreadyHeld = tx.holdReason() != null;
        var change = alreadyHeld ? new Change.Append() : new Change.Hold(reasonFor(entry.materials()));
        if (!journal.transition(c, entry.txId(), tx.lastSeq(), change, event, clock.instant())) {
            throw new IllegalStateException("거래 상태가 읽은 뒤 바뀌어 종료 기록을 반영하지 않았습니다: " + entry.txId());
        }
        return alreadyHeld ? Applied.ANNOTATED : Applied.HELD;
    }

    static String reasonFor(Materials materials) {
        return switch (materials) {
            case UNTOUCHED -> BEFORE_MATERIALS;
            case TAKEN -> AFTER_MATERIALS;
            case UNCERTAIN -> MATERIALS_UNCERTAIN;
        };
    }

    private static String truncate(String value) {
        return value.length() <= 500 ? value : value.substring(0, 500);
    }
}
