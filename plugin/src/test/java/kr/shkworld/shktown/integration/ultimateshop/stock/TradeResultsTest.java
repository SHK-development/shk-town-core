package kr.shkworld.shktown.integration.ultimateshop.stock;

import cn.superiormc.ultimateshop.methods.ProductTradeStatus.Status;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TradeResultsTest {

    @Test
    void sameStatusMeansDifferentReasonForBuyAndSell() {
        assertEquals("bought", TradeResults.state(true, Status.DONE));
        assertEquals("sold", TradeResults.state(false, Status.DONE));
        assertEquals("buy_stock", TradeResults.state(true, Status.SERVER_MAX));
        assertEquals("sell_limit", TradeResults.state(false, Status.SERVER_MAX));
        assertEquals("money", TradeResults.state(true, Status.NOT_ENOUGH));
        assertEquals("items", TradeResults.state(false, Status.NOT_ENOUGH));
    }

    @Test
    void onlyDoneCountsAsSuccess() {
        for (Status status : Status.values()) {
            if (status != Status.DONE) {
                String state = TradeResults.state(true, status);
                assertEquals(false, state.equals("bought") || state.equals("sold"), status.name());
            }
        }
    }

    @Test
    void tradeQuantityIsNeverCorrected() {
        assertEquals(1, TradeCommand.validQuantity("1"));
        assertEquals(720, TradeCommand.validQuantity("720"));
        assertEquals(0, TradeCommand.validQuantity("0"));
        assertEquals(0, TradeCommand.validQuantity("-1"));
        assertEquals(0, TradeCommand.validQuantity("721"));
        assertEquals(0, TradeCommand.validQuantity("1.5"));
    }
}
