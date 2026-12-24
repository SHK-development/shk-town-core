package kr.shkworld.shktown.service.transit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import kr.shkworld.shktown.core.bank.LedgerKind;
import kr.shkworld.shktown.core.transit.BlockedState;
import kr.shkworld.shktown.core.transit.Refusal;
import kr.shkworld.shktown.core.transit.Station;
import kr.shkworld.shktown.core.transit.TransitMode;
import kr.shkworld.shktown.message.Messages;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import org.junit.jupiter.api.Test;

class TransitMessagesTest {
    private static final Messages MESSAGES = Messages.defaults();

    private static String plain(TripOutcome outcome) {
        var out = new StringBuilder();
        append(TripMessages.of(MESSAGES, outcome), out);
        return out.toString();
    }

    /** 테스트 클래스패스의 Adventure 버전이 섞여 있어 PlainTextComponentSerializer 대신 직접 이어 붙인다. */
    private static void append(Component component, StringBuilder out) {
        if (component instanceof TextComponent text) {
            out.append(text.content());
        }
        component.children().forEach(child -> append(child, out));
    }

    @Test
    void everyRefusalAndBlockedStateHasAMessage() {
        for (var reason : Refusal.values()) {
            assertTrue(MESSAGES.keys().contains("transit.refused." + TripMessages.key(reason)), "거절 문구 없음: " + reason);
        }
        for (var state : BlockedState.values()) {
            assertTrue(MESSAGES.keys().contains("transit.blocked." + state.key()), "상태 문구 없음: " + state);
        }
    }

    @Test
    void arrivalAndRefusalTextsCarryTheValues() {
        var station = new Station("farm", TransitMode.BUS, "농장 앞", "world", 1, 64, 1, 0, 0, java.util.Optional.empty());

        assertEquals("농장 앞에 도착했습니다. 요금 1,300원", plain(new TripOutcome.Arrived(station, 1300, UUID.randomUUID())));
        assertEquals("잔액이 부족합니다. 요금은 300원입니다.",
                plain(new TripOutcome.Refused(Refusal.INSUFFICIENT_FUNDS, null, 300)));
        assertEquals("지금은 이용할 수 없습니다. 기절한 상태에서는 탈 수 없습니다.",
                plain(new TripOutcome.Refused(Refusal.BLOCKED_STATE, BlockedState.FAINTED, 300)));
    }

    @Test
    void failureTextsTellWhatHappenedToTheMoney() {
        assertTrue(plain(new TripOutcome.Unavailable()).contains("돈은 빠지지 않았습니다"));
        assertTrue(plain(new TripOutcome.Refunded(SafeTeleportMover.NO_SAFE_SPOT, 300)).contains("요금은 돌려드렸습니다"));
        assertTrue(plain(new TripOutcome.Refunded(SafeTeleportMover.TELEPORT_REFUSED, 300)).contains("요금은 돌려드렸습니다"));
        assertTrue(plain(new TripOutcome.Held(UUID.randomUUID())).contains("관리자에게 문의"));
        var pending = plain(new TripOutcome.PendingEarlier(java.util.Optional.empty()));
        assertTrue(pending.contains("관리자에게 문의"), pending);
        assertNotEquals(plain(new TripOutcome.Busy()), pending, "처리 중과 확인 대기는 다른 안내여야 한다");
    }

    @Test
    void transitFareLedgerKindHasADisplayName() {
        assertTrue(MESSAGES.keys().contains("bank.kind." + LedgerKind.TRANSIT_FARE.name()));
        assertEquals(TripFareService.TX_TYPE, LedgerKind.TRANSIT_FARE.name(), "수입 훅 출처 이름과 장부 종류가 같아야 장부에 남는다");
    }
}
