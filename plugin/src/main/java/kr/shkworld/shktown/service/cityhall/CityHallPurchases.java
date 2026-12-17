package kr.shkworld.shktown.service.cityhall;

import kr.shkworld.shktown.core.cityhall.CityHallCatalog.Quote;
import kr.shkworld.shktown.core.treasury.TreasuryTypes.Kind;
import kr.shkworld.shktown.core.treasury.TreasuryTypes.Outcome;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.cityhall.CityHallStockStorage;
import kr.shkworld.shktown.persistence.treasury.TreasuryStorage;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;

/**
 * 시청 물품 주문 결제 (CITYHALL-REQ-013·014). 값은 시청 공금(국고)에서 치르고 직원 지갑은 건드리지 않는다. 공금 차감 한 줄
 * ({@code treasury_entries}: 주문자 UUID, 상품·수량, 주문 번호)과 창고 입고가 <b>한 트랜잭션</b>이므로 돈만 나가고 물품이
 * 없거나, 물품만 들어오고 돈이 안 나가는 일이 없다. 같은 주문 번호는 한 번만 반영된다 (멱등). 공금이 모자라도 차감한다 (적자 허용).
 */
public final class CityHallPurchases {
    /** 장부에 남기는 주문 번호 접두어. 장부 {@code ref_key}는 80자 이내다. */
    static final String REF_PREFIX = "cityhall-shop:";

    public enum Status { PURCHASED, NO_ACCOUNT, DUPLICATE }

    /** @param balanceAfter 차감 뒤 공금 잔액 (적자 알림 판정용, {@code PURCHASED}일 때만 의미가 있다) */
    public record Purchase(Status status, long balanceAfter) {
        public boolean purchased() {
            return status == Status.PURCHASED;
        }
    }

    private final TreasuryStorage treasury;
    private final CityHallStockStorage stock;

    public CityHallPurchases(TreasuryStorage treasury, CityHallStockStorage stock) {
        this.treasury = treasury;
        this.stock = stock;
    }

    /**
     * [비동기] 공금에서 {@code quote.total()}을 빼고 창고에 입고한다. 계정이 없거나 이미 반영된 주문이면 아무것도 바꾸지 않는다.
     *
     * @param account   공금 계정 ID (civil-service.yml 시청 {@code duty.fund.account})
     * @param orderer   주문자 (장부의 actor)
     * @param orderId   주문 번호 (재시도해도 같은 값)
     * @param note      장부에 남길 설명 (상품·수량·주문자 이름)
     */
    public Purchase purchase(Connection connection, String account, UUID orderer, UUID orderId, Quote quote, String note,
                             long now) throws SQLException {
        return JdbcTransaction.run(connection, c -> {
            var paid = treasury.withdraw(c, account, quote.total(), Kind.WITHDRAW, REF_PREFIX + orderId,
                    orderer.toString(), note, now);
            if (paid.outcome() != Outcome.APPLIED) {
                return new Purchase(paid.outcome() == Outcome.DUPLICATE ? Status.DUPLICATE : Status.NO_ACCOUNT, paid.balanceAfter());
            }
            for (var line : quote.lines()) {
                stock.add(c, line.itemId(), line.count(), now);
            }
            return new Purchase(Status.PURCHASED, paid.balanceAfter());
        });
    }
}
