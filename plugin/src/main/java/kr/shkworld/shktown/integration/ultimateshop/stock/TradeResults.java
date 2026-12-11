package kr.shkworld.shktown.integration.ultimateshop.stock;

import cn.superiormc.ultimateshop.methods.ProductTradeStatus;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** 화면에 보여 줄 플레이어별 마지막 거래 결과. UltimateShop이 돌려준 값만 담는다. */
public final class TradeResults {

    /**
     * @param state  화면이 문구를 고르는 코드. 예: {@code bought}, {@code sold}, {@code buy_stock}
     * @param amount 실제 거래 수량. 실패면 0
     * @param money  실제 오간 금액. 실패면 0
     */
    public record Result(String state, int amount, BigDecimal money) {
        static final Result NONE = failed("none");

        static Result failed(String state) {
            return new Result(state, 0, BigDecimal.ZERO);
        }
    }

    private final Map<UUID, Result> results = new HashMap<>();

    public Result get(UUID player) {
        return results.getOrDefault(player, Result.NONE);
    }

    void put(UUID player, Result result) {
        results.put(player, result);
    }

    /** 구매는 낸 돈(take), 판매는 받은 돈(give)을 금액으로 쓴다. */
    static Result of(boolean buy, ProductTradeStatus status) {
        if (status == null) {
            return Result.failed(state(buy, null));
        }

        if (status.getStatus() != ProductTradeStatus.Status.DONE) {
            return Result.failed(state(buy, status.getStatus()));
        }

        Collection<BigDecimal> money = buy
                ? status.getTakeResult().getResultMap().values()
                : status.getGiveResult().getResultMap().values();

        return new Result(state(buy, status.getStatus()), status.getAmount(),
                money.stream().reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    static String state(boolean buy, ProductTradeStatus.Status status) {
        if (status == null) {
            return "error";
        }

        return switch (status) {
            case DONE -> buy ? "bought" : "sold";
            case SERVER_MAX -> buy ? "buy_stock" : "sell_limit";
            case PLAYER_MAX -> "player_limit";
            case NOT_ENOUGH -> buy ? "money" : "items";
            case INVENTORY_FULL -> "inventory";
            case PERMISSION -> "permission";
            case REQUIRE_CONDITION_NOT_MEET -> "condition";
            case API_CANCEL -> "blocked";
            case ERROR -> "error";
        };
    }
}
