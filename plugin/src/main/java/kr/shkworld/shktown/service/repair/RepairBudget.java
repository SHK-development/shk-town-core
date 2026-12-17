package kr.shkworld.shktown.service.repair;

import kr.shkworld.shktown.core.treasury.TreasuryTypes.Kind;
import kr.shkworld.shktown.core.treasury.TreasuryTypes.Outcome;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.treasury.TreasuryStorage;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * 기관 수리 NPC의 수리비를 그 기관 예산에서 낸다 (REPAIR-REQ-061, [임시] R-4). 플레이어 지갑이 아니므로 영수증
 * 결제 없이 예산 장부 한 줄로 처리한다: {@code 차감 → 장비 반영 → 반영 실패 시 되돌리기}.
 * 같은 {@code refKey}는 장부가 한 번만 반영하므로 중복 호출이 안전하다 (멱등). 예산이 모자라도 차감한다 (적자 허용).
 */
public final class RepairBudget {
    public static final String ACTOR = "repair";

    public enum Charge { CHARGED, NO_ACCOUNT, DUPLICATE }

    public record Charged(Charge result, long balanceAfter) {
        public boolean charged() {
            return result == Charge.CHARGED;
        }
    }

    private final TreasuryStorage treasury;

    public RepairBudget(TreasuryStorage treasury) {
        this.treasury = treasury;
    }

    /** [비동기] 기관 예산에서 수리비를 뺀다. 계정이 없으면 아무것도 바꾸지 않는다. */
    public Charged charge(Connection connection, String account, long fee, String refKey, String note, long now)
            throws SQLException {
        var result = JdbcTransaction.run(connection,
                c -> treasury.withdraw(c, account, fee, Kind.WITHDRAW, refKey, ACTOR, note, now));
        return new Charged(switch (result.outcome()) {
            case APPLIED -> Charge.CHARGED;
            case DUPLICATE -> Charge.DUPLICATE;
            case NO_ACCOUNT -> Charge.NO_ACCOUNT;
        }, result.balanceAfter());
    }

    /** [비동기] 차감은 됐으나 장비에 반영하지 못했을 때 같은 금액을 돌려놓는다. 같은 refKey로 한 번만 반영된다. */
    public boolean undo(Connection connection, String account, long fee, String refKey, String note, long now)
            throws SQLException {
        var result = JdbcTransaction.run(connection,
                c -> treasury.deposit(c, account, fee, Kind.DEPOSIT, refKey + ":undo", ACTOR, note, now));
        return result.outcome() == Outcome.APPLIED;
    }
}
