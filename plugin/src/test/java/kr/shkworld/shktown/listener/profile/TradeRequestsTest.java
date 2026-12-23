package kr.shkworld.shktown.listener.profile;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TradeRequestsTest {
    @ParameterizedTest
    @ValueSource(strings = {"/trade Steve", "/axtrade Steve", "/AxTrade  Steve", "/axtrade:trade Steve"})
    void 이름으로_신청하는_명령만_막는다(String message) {
        assertTrue(TradeRequests.requestsByName(message));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/trade", "/trade accept Steve", "/axtrade DENY Steve", "/trade toggle", "/trader Steve", "/msg trade Steve"})
    void 수락과_거절과_다른_명령은_그대로_둔다(String message) {
        assertFalse(TradeRequests.requestsByName(message));
    }
}
