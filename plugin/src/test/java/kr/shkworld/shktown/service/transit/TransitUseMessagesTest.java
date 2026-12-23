package kr.shkworld.shktown.service.transit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import kr.shkworld.shktown.core.transit.TaxiMenu;
import kr.shkworld.shktown.message.Messages;
import org.junit.jupiter.api.Test;

class TransitUseMessagesTest {
    private static final Messages MESSAGES = Messages.defaults();

    @Test
    void everyWaitCancelReasonHasAMessage() {
        for (var reason : kr.shkworld.shktown.core.transit.RideWait.Cancel.values()) {
            assertTrue(MESSAGES.keys().contains("transit-use.bus.wait-cancel." + reason.key()), "취소 문구 없음: " + reason);
            assertTrue(MESSAGES.keys().contains("transit-use.taxi.cancel." + reason.key()), "택시 취소 문구 없음: " + reason);
        }
    }

    @Test
    void everyReasonATaxiCannotBeCalledHasAMessage() {
        for (var state : TaxiMenu.State.values()) {
            var keys = switch (state) {
                case READY -> List.<String>of();
                case OFF -> List.of("closed");
                case AWAY -> List.of("away-normal", "away-vip");
                default -> List.of(state.key());
            };
            keys.forEach(key -> assertTrue(MESSAGES.keys().contains("transit-use.taxi.state." + key), "문구 없음: " + key));
        }
    }

    @Test
    void playerFlowMessagesExist() {
        for (var key : List.of("players-only", "usage", "not-here", "in-use", "taxi.object", "taxi.use-phone", "taxi.reserved",
                "taxi.waiting", "taxi.riding", "taxi.arrived", "taxi.arrived-free", "taxi.ready", "train.ready", "taxi.returned", "taxi.left", "taxi.not-called",
                "taxi.cannot-cancel", "list-header", "list-line", "list-line-undecided", "list-more", "bus.object",
                "bus.teleport-object", "bus.board-name", "bus.board-here", "bus.board-coming", "bus.board-by-click",
                "bus.board-command", "bus.no-line", "bus.waiting", "bus.bell-off", "bus.reserved-action", "bus.last-loop",
                "bus.last-loop-ended", "bus.boarded", "bus.bell-by-click", "bus.bell-by-sneak", "bus.stopped-bar",
                "bus.moving-bar", "bus.stopped-action", "bus.moving-action", "bus.bell-action", "bus.stop-title",
                "bus.stop-subtitle", "bus.bell-on", "bus.premium-only", "bus.reserved", "bus.reserve-cancelled",
                "bus.cannot-reserve", "bus.riding", "bus.alighted", "bus.stop-blocked", "bus.returned", "bus.left",
                "rejoined", "bus.not-riding", "bus.help", "bus.put-off.blocked", "bus.put-off.route-changed",
                "rules.item", "rules.command", "rules.attack", "rules.safe-zone")) {
            assertTrue(MESSAGES.keys().contains("transit-use." + key), "문구 없음: " + key);
        }
    }

    @Test
    void commandNameIgnoresTheNamespaceAndArguments() {
        assertEquals("교통", TransitRules.name("/shktown:교통 하차"));
        assertEquals("교통", TransitRules.name("/교통"));
        assertEquals("trade", TransitRules.name("/trade 홍길동"));
    }

    @Test
    void alphaEventKindsFollowTheCollectionRule() {
        // 알파 데이터 kind는 소문자·숫자·밑줄 24자 이하 (docs/specs/core/alpha-data.md)
        for (var kind : List.of(TransitUse.EVENT_RIDE, TransitUse.EVENT_REFUSED, TransitUse.EVENT_CANCEL)) {
            assertTrue(kind.matches("[a-z0-9_]{1,24}"), kind);
        }
    }

    @Test
    void savedReturnStopSurvivesARoundTrip() {
        // 목적: 객실에서 접속이 끊긴 승객이 돌아갈 정류장을 잘못 읽어 객실에 갇히는 것을 막는다.
        var stop = new kr.shkworld.shktown.core.transit.Station("bus_cityhall", kr.shkworld.shktown.core.transit.TransitMode.BUS,
                "시청역", "island1", -10.5, 64, 20.25, 90, -5, java.util.Optional.empty());
        assertEquals(new SafeTeleportMover.Target("bus_cityhall", "island1", -10.5, 64, 20.25, 90, -5),
                TransitReturns.parse(TransitReturns.format(stop)).orElseThrow());
        assertTrue(TransitReturns.parse("bus_cityhall;island1;x;64;20;0;0").isEmpty());
        assertTrue(TransitReturns.parse("").isEmpty());
    }
}
