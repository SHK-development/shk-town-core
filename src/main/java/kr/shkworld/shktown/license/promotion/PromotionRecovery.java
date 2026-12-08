package kr.shkworld.shktown.license.promotion;

import kr.shkworld.shktown.economy.journal.EconomyTypes.Change;
import kr.shkworld.shktown.economy.journal.EconomyTypes.Outcome;
import kr.shkworld.shktown.economy.journal.EconomyTypes.ReceiptState;
import kr.shkworld.shktown.economy.journal.EconomyTypes.TransactionState;
import kr.shkworld.shktown.economy.recovery.Actor;
import kr.shkworld.shktown.economy.recovery.Actor.Capability;
import kr.shkworld.shktown.economy.recovery.TransactionRecoveryService;
import kr.shkworld.shktown.economy.recovery.TransactionRecoveryService.Check;
import kr.shkworld.shktown.economy.recovery.TransactionRecoveryService.Resolution;
import kr.shkworld.shktown.license.life.LifeLicenseRepository;
import kr.shkworld.shktown.platform.db.JdbcTransaction;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.UUID;

/**
 * T7 관리자 승급 확정 (economy.md 7.7.5, ECONOMY-DEC-010). 거래에 고정된 params로 정상 경로 T2와 <b>같은</b>
 * {@link LifeLicenseRepository#promote}를 실행하고, 승급 UPDATE·상태 전이·감사 이벤트를 한 DB 트랜잭션으로
 * 기록한다. 하나라도 실패하면 전체 롤백. 돈 출금·재료 차감은 하지 않는다 (이미 끝났다고 관리자가 명시한 경우만).
 * 비동기 스레드에서 호출한다.
 */
public final class PromotionRecovery {
    private final DataSource dataSource;
    private final TransactionRecoveryService recovery;
    private final LifeLicenseRepository licenses;

    public PromotionRecovery(DataSource dataSource, TransactionRecoveryService recovery, LifeLicenseRepository licenses) {
        this.dataSource = dataSource;
        this.recovery = recovery;
        this.licenses = licenses;
    }

    public Resolution promote(Actor actor, UUID txId, boolean materialsSettled, String reason) throws SQLException {
        var check = recovery.review(actor, Capability.RESOLVE_PROMOTE, txId, reason);
        if (check instanceof Check.Refused refused) {
            return new Resolution.Refused(refused.reason());
        }
        var review = ((Check.Ready) check).review();
        var row = review.row();
        if (!PromotionService.TX_TYPE.equals(row.txType())) {
            return new Resolution.Refused("승급 거래가 아닙니다: " + row.txType());
        }
        if (review.receipt().state() != ReceiptState.DEBITED) {
            return new Resolution.Refused("영수증이 DEBITED가 아니면 승급을 확정할 수 없습니다 (현재 "
                    + review.receipt().state() + "). 취소를 검토하세요.");
        }
        if (!materialsSettled) {
            return new Resolution.Refused("재료 차감이 확정됐다는 materials_settled 명시가 필요합니다.");
        }
        PromotionService.Target target;
        try {
            target = PromotionService.target(row.params());
        } catch (IllegalArgumentException e) {
            return new Resolution.Refused(e.getMessage());
        }
        var note = TransactionRecoveryService.note("사유=" + reason.strip() + "; materials_settled=true; "
                + target.license().getId() + " " + target.grade() + "급 → " + (target.grade() - 1) + "급");
        var event = actor.event("ADMIN_PROMOTE", Outcome.OK, ReceiptState.DEBITED, note);
        var journal = recovery.journal();
        try {
            JdbcTransaction.run(dataSource, c -> {
                if (!licenses.promote(c, row.playerId(), target.license(), target.grade(), target.requiredExperience())) {
                    throw new Rollback("승급 조건(현재 " + target.grade() + "급, 경험치 " + target.requiredExperience()
                            + " 이상)을 만족하지 않습니다. 아무것도 바꾸지 않았습니다.");
                }
                if (!journal.transition(c, row.txId(), row.lastSeq(), new Change.Close(TransactionState.CONFIRMED),
                        event, recovery.clock().instant())) {
                    throw new Rollback("그 사이 다른 처리가 거래를 먼저 바꿨습니다. 승급도 되돌렸습니다.");
                }
                return null;
            });
        } catch (Rollback r) {
            return new Resolution.Refused(r.getMessage());
        }
        try (var c = dataSource.getConnection()) {
            return new Resolution.Done(journal.find(c, row.txId()).orElseThrow());
        }
    }

    /** 트랜잭션 소유자(JdbcTransaction)가 롤백하게 하는 거부 신호. */
    private static final class Rollback extends RuntimeException {
        Rollback(String message) {
            super(message, null, false, false);
        }
    }
}
