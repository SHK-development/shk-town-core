package kr.shkworld.shktown.service.transit;

import kr.shkworld.shktown.core.economy.EconomyTypes.EventRow;
import kr.shkworld.shktown.core.economy.EconomyTypes.ReceiptState;
import kr.shkworld.shktown.core.economy.EconomyTypes.TransactionState;
import kr.shkworld.shktown.core.economy.InFlightTransactions;
import kr.shkworld.shktown.core.economy.ReceiptPayments;
import kr.shkworld.shktown.core.economy.ReceiptPayments.DebitOutcome;
import kr.shkworld.shktown.core.economy.ReceiptPayments.DebitResult;
import kr.shkworld.shktown.core.economy.ReceiptPayments.ReceiptLookup;
import kr.shkworld.shktown.core.economy.ReceiptPayments.ReceiptReference;
import kr.shkworld.shktown.core.transit.TransitMode;
import kr.shkworld.shktown.persistence.economy.EconomySchema;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository;
import kr.shkworld.shktown.service.transit.TripFareService.Move;
import kr.shkworld.shktown.service.transit.TripFareService.Request;
import kr.shkworld.shktown.service.transit.TripFareService.Result;
import kr.shkworld.shktown.service.transit.TripFareService.Settlement;
import kr.shkworld.shktown.service.transit.TripFareService.Start;
import kr.shkworld.shktown.service.treasury.RevenueSink;
import kr.shkworld.shktown.testsupport.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 교통 요금의 핵심 약속: 요금은 이동이 끝난 거래에서만 확정되고 정확히 한 번만 빠지며, 이동하지 못하면 영수증 환불을
 * 확인한 뒤에만 닫는다. 출금 여부·환불 여부를 알 수 없으면 닫지 않고 보류한다. 잔액 부족은 기록·출금 없이 거절한다.
 */
abstract class TripFareServiceContract {
    abstract DataSource newDatabase() throws Exception;

    private final EconomyTransactionRepository journal = new EconomyTransactionRepository();
    private final FakePayments payments = new FakePayments();
    private final RecordingRevenue revenue = new RecordingRevenue();
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T05:00:00Z"));
    private final InFlightTransactions inFlight = new InFlightTransactions();
    private final TripFareService service = new TripFareService(journal, payments, inFlight, clock, UUID::randomUUID, revenue);
    private DataSource db;
    private final UUID player = UUID.randomUUID();

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
        EconomySchema.initialize(db);
    }

    private Request request() {
        return new Request(player, TransitMode.BUS, "plaza", "farm", 300, "money");
    }

    private Start.Started start() throws SQLException {
        try (var c = db.getConnection()) {
            return assertInstanceOf(Start.Started.class, service.start(c, request()));
        }
    }

    /** 출금 뒤 이동 결과까지 정산하고 기록한다. */
    private Result ride(Start.Started started, Move move) throws SQLException {
        var settlement = service.beforeMove(started).orElseGet(() -> service.afterMove(started, move));
        try (var c = db.getConnection()) {
            return service.record(c, started, settlement);
        }
    }

    private TransactionState state(UUID tx) throws SQLException {
        try (var c = db.getConnection()) {
            return journal.find(c, tx).orElseThrow().state();
        }
    }

    private String holdReason(UUID tx) throws SQLException {
        try (var c = db.getConnection()) {
            return journal.find(c, tx).orElseThrow().holdReason();
        }
    }

    private List<String> eventTypes(UUID tx) throws SQLException {
        try (var c = db.getConnection()) {
            return journal.events(c, tx).stream().map(EventRow::eventType).toList();
        }
    }

    @Test
    void debitedAndMovedConfirmsExactlyOnceAndCreditsRevenueOnce() throws Exception {
        var started = start();

        assertEquals(Result.CONFIRMED, ride(started, new Move.Moved()));

        assertEquals(TransactionState.CONFIRMED, state(started.txId()));
        assertEquals(1, payments.debits.size(), "요금은 정확히 한 번 출금");
        assertEquals(List.of(started.txId().toString()), payments.debits.stream().map(ReceiptReference::value).toList());
        assertEquals(0, payments.refunds.size());
        assertEquals(List.of("TRANSIT_FARE:300:" + started.txId()), revenue.credits);
        assertEquals(List.of("INTENT", "DEBIT_RESULT", "MOVED"), eventTypes(started.txId()));
    }

    @Test
    void insufficientBalanceIsRefusedBeforeAnyRecordOrDebit() throws Exception {
        payments.balance = Optional.of(new BigDecimal("299"));

        try (var c = db.getConnection()) {
            assertInstanceOf(Start.Insufficient.class, service.start(c, request()));
        }

        assertEquals(0, payments.debits.size(), "잔액 부족이면 출금을 시도하지 않는다");
        try (var c = db.getConnection()) {
            assertEquals(0, count(c), "거래 행도 남기지 않는다");
        }
    }

    @Test
    void exactBalanceCanRideAndUnreadableBalanceFallsThroughToTheDebit() throws Exception {
        payments.balance = Optional.of(new BigDecimal("300"));
        assertEquals(Result.CONFIRMED, ride(start(), new Move.Moved()));

        payments.balance = Optional.empty();
        payments.next = DebitOutcome.NOT_DEBITED;
        assertEquals(Result.CANCELLED, ride(start(), new Move.Moved()), "잔액을 몰라도 출금이 최종 판정한다");
    }

    @Test
    void notDebitedCancelsWithoutMovingAndAllowsRetry() throws Exception {
        payments.next = DebitOutcome.NOT_DEBITED;
        var started = start();

        assertEquals(Optional.of(new Settlement.Cancel()), service.beforeMove(started), "출금이 없으면 이동하지 않는다");
        try (var c = db.getConnection()) {
            assertEquals(Result.CANCELLED, service.record(c, started, new Settlement.Cancel()));
        }

        assertEquals(TransactionState.CANCELLED, state(started.txId()));
        assertEquals(List.of(), revenue.credits, "취소된 거래는 수입이 아니다");
        payments.next = DebitOutcome.DEBITED;
        start(); // 취소된 구간은 다시 탈 수 있다
    }

    @Test
    void unknownDebitIsHeldWithoutMoving() throws Exception {
        payments.next = DebitOutcome.UNKNOWN;
        var started = start();

        assertEquals(Result.HELD, ride(started, new Move.Moved()));

        assertEquals(TransactionState.INTENT, state(started.txId()));
        assertEquals(TripFareService.RECEIPT_UNKNOWN, holdReason(started.txId()));
        assertEquals(0, payments.refunds.size(), "출금 여부를 모르면 환불도 하지 않는다");
        assertEquals(List.of(), revenue.credits);
    }

    @Test
    void moveFailureRefundsVerifiesTheReceiptAndCancels() throws Exception {
        var started = start();

        assertEquals(Result.REFUNDED, ride(started, new Move.Failed("no-safe-spot")));

        assertEquals(TransactionState.CANCELLED, state(started.txId()));
        assertEquals(1, payments.refunds.size(), "이동하지 못했으면 정확히 한 번 환불");
        assertEquals(started.txId().toString(), payments.refunds.getFirst().value());
        assertEquals(List.of(), revenue.credits, "환불된 요금은 수입이 아니다");
        assertEquals(List.of("INTENT", "DEBIT_RESULT", "MOVE_FAILED", "REFUNDED"), eventTypes(started.txId()));
    }

    @Test
    void refundNotConfirmedIsHeldForAdminInsteadOfClosed() throws Exception {
        payments.refundWorks = false;
        var started = start();

        assertEquals(Result.HELD, ride(started, new Move.Failed("teleport-refused")));

        assertEquals(TransactionState.INTENT, state(started.txId()), "환불을 확인하기 전에는 닫지 않는다");
        assertEquals(TripFareService.REFUND_FAILED, holdReason(started.txId()));
        assertEquals(List.of(), revenue.credits);
    }

    @Test
    void refundThatThrowsIsHeldToo() throws Exception {
        payments.refundThrows = true;
        var started = start();

        assertEquals(Result.HELD, ride(started, new Move.Failed("exception")));

        assertEquals(TripFareService.REFUND_FAILED, holdReason(started.txId()));
    }

    @Test
    void sameSegmentInFlightIsNotChargedTwice() throws Exception {
        var first = start();

        try (var c = db.getConnection()) {
            var second = assertInstanceOf(Start.Duplicate.class, service.start(c, request()));
            assertEquals(Optional.of(first.txId()), second.existing());
        }
        assertEquals(1, payments.debits.size(), "중복 요청은 출금하지 않는다");
        assertEquals(Result.CONFIRMED, ride(first, new Move.Moved()));
        start(); // 끝난 뒤에는 다시 탈 수 있다
    }

    @Test
    void longStationIdsStillFitTheScopeKeyAndKeepTheDuplicateGuard() throws Exception {
        // 레지스트리 id는 48자까지라 mode:from:to가 64자를 넘는다. 넘으면 해시로 줄여 INSERT가 실패하지 않아야 한다.
        var from = "a".repeat(48);
        var to = "b".repeat(48);
        var longRequest = new Request(player, TransitMode.BUS, from, to, 300, "money");
        assertTrue(longRequest.scopeKey().length() <= 64, longRequest.scopeKey());
        assertNotEquals(longRequest.scopeKey(),
                new Request(player, TransitMode.BUS, from, "c".repeat(48), 300, "money").scopeKey());
        try (var c = db.getConnection()) {
            var first = assertInstanceOf(Start.Started.class, service.start(c, longRequest));
            assertInstanceOf(Start.Duplicate.class, service.start(c, longRequest));
            assertEquals(from, paramsOf(c, first.txId()).get("from"));
        }
    }

    private static java.util.Map<?, ?> paramsOf(java.sql.Connection c, UUID tx) throws SQLException {
        try (var st = c.prepareStatement("SELECT params FROM economy_transactions WHERE tx_id = ?")) {
            st.setString(1, tx.toString());
            try (var rs = st.executeQuery()) {
                assertTrue(rs.next());
                return new com.google.gson.Gson().fromJson(rs.getString(1), java.util.Map.class);
            }
        }
    }

    @Test
    void differentSegmentOfTheSamePlayerIsNotBlockedByTheScope() throws Exception {
        start();
        try (var c = db.getConnection()) {
            assertInstanceOf(Start.Started.class,
                    service.start(c, new Request(player, TransitMode.BUS, "plaza", "hall", 300, "money")));
        }
    }

    @Test
    void recordFailureLeavesTheIntentOpenAndReleasesTheInFlightMark() throws Exception {
        var started = start();
        var settlement = service.beforeMove(started).orElseGet(() -> service.afterMove(started, new Move.Moved()));
        var dead = newDatabase(); // 거래 테이블이 없는 DB: 기록이 실패한다

        try (var c = dead.getConnection()) {
            assertThrows(SQLException.class, () -> service.record(c, started, settlement));
        }

        assertEquals(TransactionState.INTENT, state(started.txId()), "기록하지 못하면 INTENT로 남아 점검이 보류한다");
        assertEquals(List.of(), revenue.credits);
        try (var c = db.getConnection()) { // 등록이 풀려 있어야 같은 거래를 점검·해소할 수 있다
            assertDoesNotThrow(() -> inFlight.register(started.txId()));
        }
    }

    @Test
    void startFailureDoesNotDebit() throws Exception {
        var dead = newDatabase();

        try (var c = dead.getConnection()) {
            assertThrows(SQLException.class, () -> service.start(c, request()));
        }

        assertEquals(0, payments.debits.size(), "의도 기록(T1)이 실패하면 출금하지 않는다 (fail-closed)");
    }

    @Test
    void paramsRecordTheSegmentForRecovery() throws Exception {
        var started = start();

        try (var c = db.getConnection()) {
            var params = journal.find(c, started.txId()).orElseThrow().params();
            assertTrue(params.contains("\"mode\":\"bus\"") && params.contains("\"from\":\"plaza\"")
                    && params.contains("\"to\":\"farm\"") && params.contains("\"fare\":300"), params);
        }
    }

    // --- 국고 귀속 (같은 트랜잭션) ---

    @Test
    void treasuryShareIsCreditedOnlyOnConfirm() throws Exception {
        var treasury = new kr.shkworld.shktown.persistence.treasury.TreasuryStorage();
        treasury.initialize(db);
        var share = new kr.shkworld.shktown.core.treasury.RevenueShare(
                java.util.Map.of(TripFareService.TX_TYPE, new BigDecimal("10")));
        var svc = new TripFareService(journal, payments, inFlight, clock, UUID::randomUUID,
                new kr.shkworld.shktown.service.treasury.TreasuryRevenueSink(treasury, share));

        for (var move : List.<Move>of(new Move.Moved(), new Move.Failed("no-safe-spot"))) {
            Start.Started started;
            try (var c = db.getConnection()) {
                started = assertInstanceOf(Start.Started.class, svc.start(c, request()));
            }
            var settlement = svc.beforeMove(started).orElseGet(() -> svc.afterMove(started, move));
            try (var c = db.getConnection()) {
                svc.record(c, started, settlement);
            }
        }

        try (var c = db.getConnection()) {
            assertEquals(30, treasury.find(c, "treasury").orElseThrow().balance(), "확정된 300원의 10%만, 환불 건은 0");
        }
    }

    // --- 경찰 이동 이용료: 같은 결제 절차를 거래 유형 POLICE_TELEPORT_FEE로 쓴다 (CIVIL-REQ-026) ---

    private final TripFareService policeFee = new TripFareService(
            kr.shkworld.shktown.service.civil.PoliceTeleportService.TX_TYPE, journal, payments, inFlight, clock,
            UUID::randomUUID, revenue);

    private Request policeRequest() {
        return new Request(player, "police-tp", "police_hq", "police_post", 500, "money");
    }

    private Start.Started policeStart() throws SQLException {
        try (var c = db.getConnection()) {
            return assertInstanceOf(Start.Started.class, policeFee.start(c, policeRequest()));
        }
    }

    private Result policeRide(Start.Started started, Move move) throws SQLException {
        var settlement = policeFee.beforeMove(started).orElseGet(() -> policeFee.afterMove(started, move));
        try (var c = db.getConnection()) {
            return policeFee.record(c, started, settlement);
        }
    }

    @Test
    void policeFeeIsOwnTransactionTypeDebitedOnceAndSunkOnConfirm() throws Exception {
        var started = policeStart();

        assertEquals(Result.CONFIRMED, policeRide(started, new Move.Moved()));

        try (var c = db.getConnection()) {
            var row = journal.find(c, started.txId()).orElseThrow();
            assertEquals("POLICE_TELEPORT_FEE", row.txType());
            assertEquals(player, row.playerId(), "이용료는 플레이어 지갑에서만 빠진다");
            assertEquals(TransactionState.CONFIRMED, row.state());
        }
        assertEquals(1, payments.debits.size(), "이용료는 정확히 한 번 출금");
        assertEquals(List.of("POLICE_TELEPORT_FEE:500:" + started.txId()), revenue.credits,
                "수입 훅은 장부 종류·귀속 비율을 고르는 출처 이름으로 불린다");
        assertEquals(List.of("INTENT", "DEBIT_RESULT", "MOVED"), eventTypes(started.txId()));
    }

    @Test
    void policeFeeIsRefundedWhenTheTeleportFailsAndIsNotRevenue() throws Exception {
        var started = policeStart();

        assertEquals(Result.REFUNDED, policeRide(started, new Move.Failed("no-safe-spot")));

        assertEquals(TransactionState.CANCELLED, state(started.txId()));
        assertEquals(1, payments.refunds.size());
        assertEquals(List.of(), revenue.credits, "환불된 이용료는 수입(장부 지출)이 아니다");
    }

    @Test
    void policeFeeBelowBalanceIsRefusedWithoutRecordOrDebit() throws Exception {
        payments.balance = Optional.of(new BigDecimal("499"));

        try (var c = db.getConnection()) {
            assertInstanceOf(Start.Insufficient.class, policeFee.start(c, policeRequest()));
            assertEquals(0, count(c));
        }
        assertEquals(0, payments.debits.size());
    }

    @Test
    void policeFeeUnknownDebitIsHeldAndSameSegmentIsNotChargedTwice() throws Exception {
        var first = policeStart();
        try (var c = db.getConnection()) {
            var second = assertInstanceOf(Start.Duplicate.class, policeFee.start(c, policeRequest()));
            assertEquals(Optional.of(first.txId()), second.existing());
        }
        assertEquals(1, payments.debits.size(), "처리 중 같은 구간 재요청은 출금하지 않는다");
        assertEquals(Result.CONFIRMED, policeRide(first, new Move.Moved()));

        payments.next = DebitOutcome.UNKNOWN;
        var held = policeStart();
        assertEquals(Result.HELD, policeRide(held, new Move.Moved()), "출금 여부를 모르면 이동하지 않고 보류");
        assertEquals(TransactionState.INTENT, state(held.txId()));
        assertEquals(TripFareService.RECEIPT_UNKNOWN, holdReason(held.txId()));
    }

    @Test
    void policeAndTransitFaresOfTheSamePlayerDoNotShareAScope() throws Exception {
        var transit = start();
        var police = policeStart();

        assertNotEquals(transit.txId(), police.txId());
        assertEquals(2, payments.debits.size());
    }

    private static int count(java.sql.Connection c) throws SQLException {
        try (var statement = c.createStatement(); var rs = statement.executeQuery("SELECT COUNT(*) FROM economy_transactions")) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private static final class RecordingRevenue implements RevenueSink {
        final List<String> credits = new ArrayList<>();

        @Override
        public long credit(java.sql.Connection c, UUID txId, String source, BigDecimal paid, Instant now) {
            credits.add(source + ":" + paid.toPlainString() + ":" + txId);
            return 0;
        }
    }

    private static final class FakePayments implements ReceiptPayments {
        volatile DebitOutcome next = DebitOutcome.DEBITED;
        volatile Optional<BigDecimal> balance = Optional.of(new BigDecimal("100000"));
        volatile boolean refundWorks = true;
        volatile boolean refundThrows;
        final CopyOnWriteArrayList<ReceiptReference> debits = new CopyOnWriteArrayList<>();
        final CopyOnWriteArrayList<ReceiptReference> refunds = new CopyOnWriteArrayList<>();
        private final CopyOnWriteArrayList<String> refunded = new CopyOnWriteArrayList<>();

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public Optional<BigDecimal> balance(UUID player, String currency) {
            return balance;
        }

        @Override
        public DebitResult debit(UUID player, String currency, BigDecimal amount, ReceiptReference reference) {
            debits.add(reference);
            var observed = next == DebitOutcome.DEBITED ? ReceiptState.DEBITED
                    : next == DebitOutcome.NOT_DEBITED ? ReceiptState.MISSING : null;
            return new DebitResult(next, observed, next.name());
        }

        @Override
        public boolean refund(UUID player, String currency, ReceiptReference reference) {
            if (refundThrows) {
                throw new IllegalStateException("MeowEco 오류");
            }
            refunds.add(reference);
            if (refundWorks) {
                refunded.add(reference.value());
            }
            return refundWorks;
        }

        @Override
        public ReceiptLookup lookup(UUID player, String currency, ReceiptReference reference) {
            return new ReceiptLookup(refunded.contains(reference.value()) ? ReceiptState.REFUNDED : ReceiptState.DEBITED, null);
        }
    }
}
