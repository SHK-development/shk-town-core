package kr.shkworld.shktown.core.transit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import kr.shkworld.shktown.core.location.LocationRegistry;
import org.junit.jupiter.api.Test;

class TrainLineTest {
    private static final Map<String, Object> END_1 = Map.of("id", "one", "name", "1섬 기차역", "island", "island1", "gate",
            List.of("gate1", "train1"), "hall", "hall1", "area", "area1", "platform", "platform1", "arrive", "arrive1", "seller",
            "seller1", "sign", "sign1");
    private static final Map<String, Object> END_2 = Map.of("id", "two", "name", "2섬 기차역", "island", "island2", "gate", "gate2",
            "hall", "hall2", "platform", "platform2");

    private static LocationRegistry registry(String... without) {
        var points = new LinkedHashMap<String, Object>();
        int x = 0;
        for (var id : List.of("gate1", "hall1", "platform1", "arrive1", "seller1", "sign1", "gate2", "hall2", "platform2")) {
            points.put(id, TransitTestNetwork.point("world", x, 64, 0));
            x += 100;
        }
        List.of(without).forEach(points::remove);
        var zones = Map.of("area1", zone(95, 60, -5, 130, 70, 5), "train1", zone(10, 64, 10, 20, 66, 12));
        return LocationRegistry.parse(Map.of(), points, zones, "world"::equals);
    }

    private static Map<String, Object> zone(int x, int y, int z, int x2, int y2, int z2) {
        return Map.of("kind", "train", "world", "world", "min", List.of(x, y, z), "max", List.of(x2, y2, z2));
    }

    private static TransitConfig parse(LocationRegistry registry, Map<String, Object> train) {
        return TransitConfig.parse(Map.of("train", train, "bus", Map.of("fare", 500)), registry);
    }

    private static Map<String, Object> train(Object... ends) {
        return Map.of("ticket", Map.of("price", 1200, "seller-range", 5), "line", Map.of("ends", List.of(ends),
                "hall-radius", 10));
    }

    @Test
    void twoRegisteredStationsRunTheTrain() {
        var config = parse(registry(), train(END_1, END_2));
        var line = config.train();

        assertEquals(List.of(), config.warnings());
        assertTrue(line.open());
        assertEquals(new TrainLine.Ticket("shktown:transit_train_ticket", 1200, 5), line.ticket());
        assertEquals(60, line.intervalSeconds());
        assertEquals(300, line.cooldownSeconds());
        var one = line.gateAt("world", 0, 64, 0).orElseThrow();
        assertEquals("one", one.id());
        assertEquals("one", line.gateAt("world", 15, 65, 11).orElseThrow().id(), "구역으로 적은 기차");
        assertTrue(line.gateAt("world", 21, 65, 11).isEmpty());
        assertTrue(line.gateAt("nether", 0, 64, 0).isEmpty());
        assertEquals("two", line.other(one).orElseThrow().id());
        assertEquals("platform1", one.platform().id());
        assertEquals("arrive1", one.arrive().id());
        assertEquals("platform2", line.other(one).orElseThrow().arrive().id(), "도착 자리를 따로 적지 않으면 승강장");
    }

    @Test
    void waitingStaysInTheZoneOrAroundTheWaitingPoint() {
        var line = parse(registry(), train(END_1, END_2)).train();
        var one = line.end("one").orElseThrow();
        var two = line.end("two").orElseThrow();

        assertTrue(one.waiting("world", 130.9, 64, 0));
        assertFalse(one.waiting("world", 131, 64, 0));
        assertTrue(two.waiting("world", 709, 64, 0));
        assertFalse(two.waiting("world", 712, 64, 0));
        assertFalse(two.waiting("nether", 700, 64, 0));
    }

    @Test
    void aStationWithoutItsPointsStopsTheTrainAndSaysWhatIsMissing() {
        var config = parse(registry("hall2", "seller1"), train(END_1, END_2));

        assertFalse(config.train().open());
        assertEquals(List.of("one"), config.train().ends().stream().map(TrainLine.End::id).toList());
        assertTrue(config.train().other(config.train().ends().getFirst()).isEmpty());
        var warnings = String.join(" / ", config.warnings());
        assertTrue(warnings.contains("train.line two") && warnings.contains("hall2") && warnings.contains("seller1"), warnings);
    }

    @Test
    void ticketsAreSoldNearTheSellerOnly() {
        var line = parse(registry(), train(END_1, END_2)).train();

        assertEquals("one", line.sellerNear("world", 404, 64, 0).orElseThrow().id());
        assertTrue(line.sellerNear("world", 406, 64, 0).isEmpty());
    }

    @Test
    void anUnusedTrainIsClosedWithoutWarnings() {
        var config = parse(registry(), Map.of("fare", 500));

        assertFalse(config.train().open());
        assertEquals(List.of(), config.warnings(), "옛 정액 요금은 더 읽지 않는다");
    }

    @Test
    void menuValues() {
        var tickets = new TrainMenu.Tickets(1000, 23, 4, Optional.of(new BigDecimal("12999.5")), true);
        var waiting = Optional.of(new TrainMenu.Waiting("2섬 기차역", 18));

        assertEquals("1,000", TrainMenu.value("ticket_price", tickets, waiting));
        assertEquals("23,000", TrainMenu.value("ticket_total", tickets, waiting));
        assertEquals("4", TrainMenu.value("ticket_have", tickets, waiting));
        assertEquals("12", TrainMenu.value("ticket_affordable", tickets, waiting));
        assertEquals("yes", TrainMenu.value("ticket_available", tickets, waiting));
        assertEquals("waiting", TrainMenu.value("train_state", tickets, waiting));
        assertEquals("18", TrainMenu.value("train_eta", tickets, waiting));
        assertEquals("2섬 기차역", TrainMenu.value("train_dest", tickets, waiting));
        assertEquals("none", TrainMenu.value("train_state", tickets, Optional.empty()));
        assertEquals("", TrainMenu.value("train_eta", tickets, Optional.empty()));
        assertFalse(TrainMenu.handles("taxi_cooldown"));
    }
}
