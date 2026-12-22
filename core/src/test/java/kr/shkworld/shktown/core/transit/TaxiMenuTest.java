package kr.shkworld.shktown.core.transit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

class TaxiMenuTest {
    private static TransitOptions.Option option(String id, TransitMode mode, String name, long fare) {
        return new TransitOptions.Option(new Station(id, mode, name, "world", 1, 64, 0, 0, 0, Optional.empty()),
                OptionalLong.of(fare), OptionalDouble.of(650), OptionalInt.of(16));
    }

    private static final TaxiMenu.View CHOOSING = new TaxiMenu.View(Optional.of(TaxiKind.NORMAL),
            List.of(option("building_17", TransitMode.BUILDING, "병원", 11_000), option("taxi_01", TransitMode.TAXI, "항구서문", 4510),
                    option("taxi_02", TransitMode.TAXI, "항구정문", 4520), option("bus_a", TransitMode.BUS, "병원앞", 3510)),
            index -> index == 0,
            Map.of(TaxiKind.NORMAL, new TaxiMenu.Status(TaxiMenu.State.READY, 12, 20, 0),
                    TaxiKind.VIP, new TaxiMenu.Status(TaxiMenu.State.COOLDOWN, 0, 20, 252)), Optional.empty(), 3);

    private static String value(String key) {
        return TaxiMenu.value("taxi_" + key, CHOOSING);
    }

    @Test
    void destinationsAreNumberedWithinTheirGroup() {
        assertEquals("1", value("building_count"));
        assertEquals("병원", value("building_1_name"));
        assertEquals("11,000", value("building_1_fare"));
        assertEquals("650", value("building_1_distance"));
        assertEquals("16", value("building_1_seconds"));
        assertEquals("yes", value("building_1_enough"));
        assertEquals("taxi_02", value("point_2_id"));
        assertEquals("no", value("point_2_enough"));
        assertEquals("3510", value("bus_1_fare_raw"));
        assertEquals("0", value("rail_count"));
        assertEquals("", value("rail_1_name"));
        assertEquals("no", value("rail_1_enough"));
    }

    @Test
    void eachKindShowsItsOwnVehiclesAndCooldown() {
        assertEquals("12", value("normal_free"));
        assertEquals("20", value("normal_total"));
        assertEquals("ready", value("normal_state"));
        assertEquals("", value("normal_cooldown_text"));
        assertEquals("cooldown", value("vip_state"));
        assertEquals("0", value("vip_free"));
        assertEquals("252", value("vip_cooldown"));
        assertEquals("4분 12초", value("vip_cooldown_text"));
        assertEquals("normal", value("kind"));
        assertEquals("3", value("wait"));
        assertEquals("0", value("cooldown"));
    }

    @Test
    void theCurrentCallIsShown() {
        var to = option("building_17", TransitMode.BUILDING, "병원", 11_000).station();
        var view = new TaxiMenu.View(Optional.empty(), List.of(), index -> false, Map.of(),
                Optional.of(new TaxiMenu.Call(TaxiKind.VIP, to, true, 9)), 3);

        assertEquals("vip", TaxiMenu.value("taxi_call_kind", view));
        assertEquals("병원", TaxiMenu.value("taxi_call_dest", view));
        assertEquals("9", TaxiMenu.value("taxi_call_eta", view));
        assertEquals("", TaxiMenu.value("taxi_wait", view));
        assertEquals("off", TaxiMenu.value("taxi_normal_state", view));
        assertEquals("", TaxiMenu.value("taxi_normal_total", view), "준비되지 않은 종류는 대수를 보이지 않는다");
    }

    @Test
    void unknownKeysReturnNull() {
        for (var key : List.of("boat_count", "bus_1_mark", "normal_bogus", "call_bogus", "cooldown_bogus", "bus_x_id", "bogus")) {
            assertNull(value(key), key);
        }
    }
}
