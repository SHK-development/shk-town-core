package kr.shkworld.shktown.service.economy;

import kr.shkworld.shktown.core.economy.Actor;

import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository;
import kr.shkworld.shktown.core.economy.EconomyTypes.Change;
import kr.shkworld.shktown.core.economy.EconomyTypes.Event;
import kr.shkworld.shktown.core.economy.EconomyTypes.EventRow;
import kr.shkworld.shktown.core.economy.EconomyTypes.Issue;
import kr.shkworld.shktown.core.economy.EconomyTypes.Outcome;
import kr.shkworld.shktown.core.economy.EconomyTypes.ReceiptState;
import kr.shkworld.shktown.core.economy.EconomyTypes.TransactionRow;
import kr.shkworld.shktown.core.economy.EconomyTypes.TransactionState;
import kr.shkworld.shktown.core.economy.InFlightTransactions;
import kr.shkworld.shktown.core.economy.ReceiptPayments;
import kr.shkworld.shktown.core.economy.ReceiptPayments.ReceiptLookup;
import kr.shkworld.shktown.core.economy.ReceiptPayments.ReceiptReference;
import kr.shkworld.shktown.core.economy.Actor.Capability;
import kr.shkworld.shktown.persistence.JdbcTransaction;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

/**
 * 미완료 거래의 조회·관리자 취소(T6)·자동 점검(T5) (economy.md 7.6, 7.7.3, 8.7). 모든 메서드는 DB와 Provider를
 * 호출하므로 <b>비동기 스레드</b>에서 부른다. Bukkit에 의존하지 않는다.
 *
 * <p>공통 안전 규칙
 * <ul>
 *   <li>이 프로세스에서 진행 중으로 등록된 거래({@link InFlightTransactions})는 건드리지 않는다.
 *       "오래됨"은 거래가 끝났다는 증거가 아니다.</li>
 *   <li>영수증 조회는 DB 트랜잭션 밖에서 하고, 전이는 조회 전에 읽은 last_seq 조건부로 한다. 그 사이 다른 처리가
 *       거래를 바꿨으면 0행이며 아무것도 쓰지 않는다 (동시 해소는 한 번만 성공).</li>
 *   <li>자산(돈·재료·라이선스)은 바꾸지 않는다. 승급 확정(T7)은 license.promotion이 이 클래스의 검토 결과로 한다.</li>
 * </ul>
 */
public final class TransactionRecoveryService {
    /** 이 시간 동안 갱신이 없어야 점검·관리자 해소 대상이 된다. 보조 조건일 뿐 종료의 증거가 아니다. */
    public static final Duration STALE_AFTER = Duration.ofMinutes(10);
    static final int MAX_REASON = 400;
    private static final int SWEEP_BATCH = 100;

    public static final String STALE_WITH_RESULTS = "STALE_WITH_RESULTS";
    public static final String STALE_RECEIPT_PREFIX = "STALE_RECEIPT_";
    /** 입금 결과를 기록하지 못한 오래된 입금형 거래의 보류 사유. */
    public static final String STALE_DEPOSIT = "STALE_DEPOSIT";
    /** 출금 영수증이 없는 입금형 거래 유형. 영수증이 늘 MISSING이므로 점검이 자동 취소하지 않고 보류한다. */
    public static final java.util.Set<String> DEPOSIT_TYPES = java.util.Set.of(SettlementGrants.TX_TYPE);
    /**
     * 자기 복구를 하는 유형. 미종료 상태로 오래 보관되는 것이 정상이라(119 선결제는 구조가 끝날 때까지, 교통 요금은 내릴 때까지) 자동 점검이
     * 건드리지 않고, 관리자 해소는 보류된 것만 받는다. 서버가 꺼진 뒤의 정리는 각 기능의 기동 복구가 한다.
     */
    public static final java.util.Set<String> SELF_RECOVERED_TYPES =
            java.util.Set.of(kr.shkworld.shktown.service.medical.RescuePaymentService.TX_TYPE,
                    kr.shkworld.shktown.service.medical.RescuePaymentService.TREATMENT_TX_TYPE,
                    kr.shkworld.shktown.service.transit.TripEscrowService.TX_TYPE);
    public static final String UNVERIFIED = "검증되지 않은 MeowEco 버전이라 거래 상태를 바꾸지 않습니다 (조회만 가능).";

    /** 해소 요청의 결과. 거부는 상태·이벤트를 바꾸지 않았다는 뜻이다. */
    public sealed interface Resolution {
        record Done(TransactionRow after) implements Resolution {}

        record Refused(String reason) implements Resolution {}
    }

    /**
     * 관리자 해소 전에 모은 근거. 재료·돈이 움직였을 가능성은 현재 영수증과 과거 이벤트로 판단한다:
     * 영수증이 MISSING/REFUNDED여도 재료는 차감됐을 수 있다 (출금 확인 후 재료를 차감하므로).
     */
    public record Review(TransactionRow row, List<EventRow> events, ReceiptLookup receipt) {
        /** 출금이 실행된 흔적 (현재 또는 과거 영수증 DEBITED/REFUNDED). */
        public boolean moneyMayHaveMoved() {
            return moved(receipt.state()) || events.stream().anyMatch(e -> moved(e.receiptState()));
        }

        /** 재료가 차감됐을 수 있음: 재료 차감 이벤트가 있거나, 출금이 실행된 흔적이 있음 (③ 실패 시 이벤트가 없다). */
        public boolean materialsMayHaveMoved() {
            return moneyMayHaveMoved() || events.stream().anyMatch(e -> e.eventType().equals("MATERIALS_TAKEN"));
        }

        /** 과거에는 출금 영수증이 관측됐는데 지금은 MISSING (Provider 저장소 이상, ECONOMY-RISK-016 계열). */
        public boolean receiptInconsistent() {
            return receipt.state() == ReceiptState.MISSING && events.stream().anyMatch(e -> moved(e.receiptState()));
        }

        private static boolean moved(ReceiptState state) {
            return state == ReceiptState.DEBITED || state == ReceiptState.REFUNDED;
        }
    }

    /** 공통 절차 1~2의 결과: 거부 사유 또는 해소 판단에 쓸 근거. */
    public sealed interface Check {
        record Refused(String reason) implements Check {}

        record Ready(Review review) implements Check {}
    }

    public record Inspection(TransactionRow row, List<EventRow> events, ReceiptLookup receipt, boolean inFlight) {}

    public record SweepReport(boolean skipped, int examined, int cancelled, int held, int inFlight, int raced) {}

    private final DataSource dataSource;
    private final EconomyTransactionRepository journal;
    private final ReceiptPayments payments;
    private final InFlightTransactions inFlight;
    private final Clock clock;
    /** false면 제한 모드 (S9 D2): 조회만 하고 상태 변경(취소·승급 확정·자동 점검)을 하지 않는다. */
    private final boolean receiptsVerified;

    public TransactionRecoveryService(DataSource dataSource, EconomyTransactionRepository journal,
                                      ReceiptPayments payments, InFlightTransactions inFlight, Clock clock) {
        this(dataSource, journal, payments, inFlight, clock, true);
    }

    /**
     * @param receiptsVerified 영수증 동작을 검증한 Provider 버전인가. 아니면 영수증 판정에 기대는 상태 변경을 모두 막는다
     *                         (조회 {@link #pending}·{@link #inspect}는 허용).
     */
    public TransactionRecoveryService(DataSource dataSource, EconomyTransactionRepository journal,
                                      ReceiptPayments payments, InFlightTransactions inFlight, Clock clock,
                                      boolean receiptsVerified) {
        this.receiptsVerified = receiptsVerified;
        this.dataSource = dataSource;
        this.journal = journal;
        this.payments = payments;
        this.inFlight = inFlight;
        this.clock = clock;
    }

    public boolean receiptsVerified() {
        return receiptsVerified;
    }

    public List<TransactionRow> pending(Actor actor, int limit) throws SQLException {
        require(actor, Capability.INSPECT);
        try (var c = dataSource.getConnection()) {
            return journal.findPending(c, staleBefore(), limit);
        }
    }

    /** 운영진 접속 알림용 건수 (권한 확인은 호출자 입구의 알림 대상 선정으로 대신한다. 내용은 노출하지 않음). */
    public int countPending() throws SQLException {
        try (var c = dataSource.getConnection()) {
            return journal.countPending(c, staleBefore());
        }
    }

    /** 거래 행, 이벤트 시간순, <b>현재</b> 영수증 상태. 읽기 전용. */
    public java.util.Optional<Inspection> inspect(Actor actor, UUID txId) throws SQLException {
        require(actor, Capability.INSPECT);
        TransactionRow row;
        List<EventRow> events;
        try (var c = dataSource.getConnection()) {
            var found = journal.find(c, txId);
            if (found.isEmpty()) {
                return java.util.Optional.empty();
            }
            row = found.get();
            events = journal.events(c, txId);
        }
        return java.util.Optional.of(new Inspection(row, events, lookup(row), inFlight.contains(txId)));
    }

    /**
     * 관리자 해소 공통 절차 1~2 (cancel·promote 공용): 권한, 사유, 거래 상태, 진행 중 여부, 보류 또는 오래됨을
     * 확인하고, DB 트랜잭션 밖에서 현재 영수증을 조회한다. 영수증 조회 불가(UNAVAILABLE)는 여기서 거부한다.
     */
    public Check review(Actor actor, Capability needed, UUID txId, String reason) throws SQLException {
        if (!actor.can(needed)) {
            return new Check.Refused("권한이 없습니다: " + needed);
        }
        if (reason == null || reason.isBlank()) {
            return new Check.Refused("사유가 필요합니다.");
        }
        if (reason.length() > MAX_REASON) {
            return new Check.Refused("사유는 " + MAX_REASON + "자 이하여야 합니다.");
        }
        if (!receiptsVerified) {
            return new Check.Refused(UNVERIFIED);
        }
        if (inFlight.contains(txId)) {
            return new Check.Refused("이 서버에서 아직 처리 중인 거래입니다. 끝난 뒤 다시 확인하세요.");
        }
        TransactionRow row;
        List<EventRow> events;
        try (var c = dataSource.getConnection()) {
            var found = journal.find(c, txId);
            if (found.isEmpty()) {
                return new Check.Refused("거래가 없습니다.");
            }
            row = found.get();
            events = journal.events(c, txId);
        }
        if (row.state() != TransactionState.INTENT) {
            return new Check.Refused("이미 종료된 거래입니다: " + row.state());
        }
        if (row.holdReason() == null && SELF_RECOVERED_TYPES.contains(row.txType())) {
            return new Check.Refused("진행 중일 수 있는 " + row.txType() + " 거래입니다. 보류된 것만 해소합니다 (서버 기동 때 자동 정리).");
        }
        if (row.holdReason() == null && !stale(row)) {
            return new Check.Refused("보류되지 않았고 마지막 갱신 후 " + STALE_AFTER.toMinutes()
                    + "분이 지나지 않은 거래입니다. 진행 중일 수 있습니다.");
        }
        if (row.currency() == null) {
            return new Check.Refused("영수증이 없는 거래 유형은 알파에서 해소할 수 없습니다: " + row.txType());
        }
        var receipt = lookup(row);
        if (receipt.state() == ReceiptState.UNAVAILABLE) {
            return new Check.Refused("영수증을 조회할 수 없습니다 (MeowEco 미가동·DB 오류 등). 해소하지 않습니다.");
        }
        return new Check.Ready(new Review(row, events, receipt));
    }

    /**
     * T6: 거래 상태만 닫는다. 돈·재료·라이선스는 바꾸지 않는다. 돈이나 재료가 움직였을 가능성이 하나라도 있으면
     * 운영진이 보정을 끝냈다는 {@code compensated} 명시가 필요하다 (영수증 MISSING·REFUNDED만으로 판단하지 않음).
     */
    public Resolution cancel(Actor actor, UUID txId, boolean compensated, String reason) throws SQLException {
        var check = review(actor, Capability.RESOLVE, txId, reason);
        if (check instanceof Check.Refused refused) {
            return new Resolution.Refused(refused.reason());
        }
        var review = ((Check.Ready) check).review();
        boolean money = review.moneyMayHaveMoved();
        boolean materials = review.materialsMayHaveMoved();
        if ((money || materials) && !compensated) {
            return new Resolution.Refused("돈 또는 재료가 움직였을 수 있습니다 (현재 영수증 " + review.receipt().state()
                    + (review.events().stream().anyMatch(e -> e.eventType().equals("MATERIALS_TAKEN"))
                    ? ", 재료 차감 기록 있음" : "") + "). 보정을 끝낸 뒤 compensated를 명시하세요.");
        }
        var note = "사유=" + reason.strip() + "; compensated=" + compensated + "; money=" + money
                + "; materials=" + materials + (review.receiptInconsistent() ? "; 영수증 불일치(과거 출금 관측, 현재 MISSING)" : "");
        var event = actor.event("ADMIN_CANCEL", Outcome.OK, review.receipt().state(), note(note));
        return close(review, TransactionState.CANCELLED, event);
    }

    /** 검토 시점의 last_seq 조건부로 종료한다. 0행이면 다른 처리가 먼저 바꾼 것이며 아무것도 쓰지 않는다. */
    private Resolution close(Review review, TransactionState to, Event event) throws SQLException {
        var tx = review.row().txId();
        boolean closed = JdbcTransaction.run(dataSource, c ->
                journal.transition(c, tx, review.row().lastSeq(), new Change.Close(to), event, clock.instant()));
        if (!closed) {
            return new Resolution.Refused("그 사이 다른 처리가 거래를 먼저 바꿨습니다. 다시 조회하세요.");
        }
        try (var c = dataSource.getConnection()) {
            return new Resolution.Done(journal.find(c, tx).orElseThrow());
        }
    }

    /**
     * T5 자동 점검 (ECONOMY-DEC-011). 보류 아님 + 오래됨 + 이 프로세스에서 진행 중 아님 + 결과 이벤트 없음 +
     * 영수증 MISSING 조회 성공일 때만 취소하고, 하나라도 어긋나면 보류한다. Provider를 쓸 수 없으면 아무것도 하지
     * 않는다 (일시적 미가동으로 대량 보류를 만들지 않음).
     */
    public SweepReport sweep() throws SQLException {
        if (!receiptsVerified || !payments.available()) {
            return new SweepReport(true, 0, 0, 0, 0, 0);
        }
        List<TransactionRow> candidates;
        try (var c = dataSource.getConnection()) {
            candidates = journal.findStale(c, staleBefore(), SWEEP_BATCH);
        }
        int cancelled = 0, held = 0, running = 0, raced = 0;
        for (var row : candidates) {
            if (inFlight.contains(row.txId()) || SELF_RECOVERED_TYPES.contains(row.txType())) {
                running++;
                continue;
            }
            List<EventRow> events;
            try (var c = dataSource.getConnection()) {
                events = journal.events(c, row.txId());
            }
            Change change;
            Event event;
            boolean onlyIntent = events.stream().allMatch(e -> e.eventType().equals("INTENT"));
            if (!onlyIntent) {
                change = new Change.Hold(STALE_WITH_RESULTS);
                event = Event.system("HELD", Outcome.UNKNOWN, null, "점검: 결과 이벤트가 있는 오래된 미완료 거래");
            } else if (DEPOSIT_TYPES.contains(row.txType())) {
                // 입금 거래에는 출금 영수증이 없어 늘 MISSING이다. MISSING을 "돈이 오가지 않음"으로 읽고 취소하면 안 된다.
                change = new Change.Hold(STALE_DEPOSIT);
                event = Event.system("HELD", Outcome.UNKNOWN, null, "점검: 입금 결과를 기록하지 못한 오래된 거래 (영수증 없음)");
            } else {
                var receipt = lookup(row);
                if (receipt.state() == ReceiptState.MISSING) {
                    change = new Change.Close(TransactionState.CANCELLED);
                    event = Event.system("AUTO_CANCEL", Outcome.OK, ReceiptState.MISSING,
                            "점검: 출금 기록 없음(MISSING), 외부 작업 결과 없음");
                } else {
                    var reason = STALE_RECEIPT_PREFIX + receipt.state();
                    change = new Change.Hold(reason);
                    event = Event.system("HELD", Outcome.UNKNOWN, receipt.state(), "점검: 영수증 " + receipt.raw());
                }
            }
            if (inFlight.contains(row.txId())) { // 방어: 조회 사이에 등록될 수 없지만 다시 확인
                running++;
                continue;
            }
            var tx = row.txId();
            var expected = row.lastSeq();
            boolean applied = JdbcTransaction.run(dataSource, c ->
                    journal.transition(c, tx, expected, change, event, clock.instant()));
            if (!applied) {
                raced++;
            } else if (change instanceof Change.Close) {
                cancelled++;
            } else {
                held++;
            }
        }
        return new SweepReport(false, candidates.size(), cancelled, held, running, raced);
    }

    /** 일관성 점검 (7.5 규칙 7). 보고만 한다. */
    public List<Issue> consistency() throws SQLException {
        try (var c = dataSource.getConnection()) {
            return journal.checkConsistency(c, staleBefore());
        }
    }

    /** 영수증 흐름(통화 있음)에서만 호출한다. 영수증 없는 거래의 조회 결과는 UNAVAILABLE로 본다. */
    private ReceiptLookup lookup(TransactionRow row) {
        if (row.currency() == null) {
            return new ReceiptLookup(ReceiptState.UNAVAILABLE, "영수증 없는 거래");
        }
        try {
            return payments.lookup(row.playerId(), row.currency(), ReceiptReference.of(row.txId()));
        } catch (RuntimeException e) {
            return new ReceiptLookup(ReceiptState.UNAVAILABLE, "조회 예외: " + e.getClass().getSimpleName());
        }
    }

    /** 이벤트 note 컬럼(VARCHAR 500)에 맞춘다. 사유는 400자 이하로 받으므로 핵심은 잘리지 않는다. */
    public static String note(String value) {
        return value.length() <= 500 ? value : value.substring(0, 500);
    }

    private boolean stale(TransactionRow row) {
        return row.updatedAt().isBefore(LocalDateTime.ofInstant(staleBefore(), ZoneOffset.UTC));
    }

    private Instant staleBefore() {
        return clock.instant().minus(STALE_AFTER);
    }

    private static void require(Actor actor, Capability capability) {
        if (!actor.can(capability)) {
            throw new SecurityException("권한이 없습니다: " + capability);
        }
    }

    /** license.promotion 등 다른 도메인이 검토 결과로 직접 전이할 때 쓰는 저장소·시계 (T7). */
    public EconomyTransactionRepository journal() {
        return journal;
    }

    public Clock clock() {
        return clock;
    }
}
