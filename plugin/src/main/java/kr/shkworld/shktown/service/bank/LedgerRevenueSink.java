package kr.shkworld.shktown.service.bank;

import kr.shkworld.shktown.core.bank.LedgerKind;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository;
import kr.shkworld.shktown.service.treasury.RevenueSink;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * 거래 확정 훅에 장부 기록을 더한다 (BANK-REQ-011). 승급·라이센스 구매·물건 구매는 확정 트랜잭션에서 국고 귀속 훅
 * ({@link RevenueSink})을 부르므로, 같은 자리에서 플레이어가 낸 금액을 장부에 남긴다. 국고 귀속을 먼저 한다.
 * 송금 수수료처럼 표에 없는 출처는 장부를 쓰지 않는다 (송금은 직접 쓴다).
 */
public final class LedgerRevenueSink implements RevenueSink {
    static final Map<String, LedgerKind> KINDS = Map.of(
            "ITEM_PURCHASE", LedgerKind.ITEM_PURCHASE,
            "REPAIR_FEE", LedgerKind.REPAIR_FEE,
            "LICENSE_PURCHASE", LedgerKind.LICENSE_PURCHASE,
            "LICENSE_PROMOTION", LedgerKind.LICENSE_PROMOTION,
            "TRANSIT_FARE", LedgerKind.TRANSIT_FARE,
            "TRANSIT_TICKET", LedgerKind.TRANSIT_FARE,
            "POLICE_TELEPORT_FEE", LedgerKind.POLICE_TELEPORT_FEE,
            "PAWN_APPRAISAL", LedgerKind.PAWN_APPRAISAL,
            "PAWN_MAGNIFIER", LedgerKind.PAWN_BUY);

    private final RevenueSink delegate;
    private final LedgerHook ledger;
    private final EconomyTransactionRepository journal;

    public LedgerRevenueSink(RevenueSink delegate, LedgerHook ledger, EconomyTransactionRepository journal) {
        this.delegate = delegate;
        this.ledger = ledger;
        this.journal = journal;
    }

    @Override
    public long credit(Connection c, UUID txId, String source, BigDecimal paid, Instant now) throws SQLException {
        long credited = delegate.credit(c, txId, source, paid, now);
        append(c, txId, source, paid);
        return credited;
    }

    @Override
    public long creditFixed(Connection c, UUID txId, String source, BigDecimal paid, long treasury, Instant now) throws SQLException {
        long credited = delegate.creditFixed(c, txId, source, paid, treasury, now);
        append(c, txId, source, paid);
        return credited;
    }

    private void append(Connection c, UUID txId, String source, BigDecimal paid) throws SQLException {
        var kind = KINDS.get(source);
        if (kind == null || paid.signum() <= 0) {
            return;
        }
        var row = journal.find(c, txId);
        if (row.isEmpty()) {
            return;
        }
        ledger.append(c, row.get().playerId(), kind, paid.negate(), null, "tx:" + txId, null);
    }
}
