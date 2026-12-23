package kr.shkworld.shktown.service.treasury;

import kr.shkworld.shktown.core.treasury.RevenueShare;
import kr.shkworld.shktown.core.treasury.TreasuryTypes;
import kr.shkworld.shktown.persistence.treasury.TreasuryStorage;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;

/** 수입원별 비율만큼을 국고 계정에 입금한다. 비율이 0이면 DB를 건드리지 않는다. */
public final class TreasuryRevenueSink implements RevenueSink {
    private final TreasuryStorage storage;
    private volatile RevenueShare share;

    public TreasuryRevenueSink(TreasuryStorage storage, RevenueShare share) {
        this.storage = storage;
        this.share = share;
    }

    /** 다시 읽기(/shktown reload config). */
    public void reload(RevenueShare share) {
        this.share = share;
    }

    @Override
    public long credit(Connection c, UUID txId, String source, BigDecimal paid, Instant now) throws SQLException {
        return creditFixed(c, txId, source, paid, share.amount(source, paid), now);
    }

    @Override
    public long creditFixed(Connection c, UUID txId, String source, BigDecimal paid, long amount, Instant now) throws SQLException {
        if (amount <= 0) {
            return 0;
        }
        var result = storage.deposit(c, TreasuryTypes.STATE, amount, TreasuryTypes.Kind.DEPOSIT, "tx:" + txId,
                "system:" + source, source, now.toEpochMilli());
        if (result.outcome() == TreasuryTypes.Outcome.NO_ACCOUNT) {
            // 국고 계정은 시작할 때 항상 만든다. 없으면 설정·스키마 오류이므로 거래 확정을 막아 조용히 새지 않게 한다.
            throw new IllegalStateException("국고 계정이 없습니다");
        }
        return amount;
    }
}
