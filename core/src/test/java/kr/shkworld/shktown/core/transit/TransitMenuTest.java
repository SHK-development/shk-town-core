package kr.shkworld.shktown.core.transit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

class TransitMenuTest {
    private static final Station STAND = new Station("stand_a", TransitMode.TAXI, "광장 승강장", "world", 0, 64, 0, 0, 0, Optional.empty());

    private static TransitOptions.Option option(int n, boolean fare, boolean distance) {
        var station = new Station("dest" + n, TransitMode.TAXI, "목적지" + n, "world", n, 64, 0, 0, 0, Optional.empty());
        return new TransitOptions.Option(station, fare ? OptionalLong.of(500 + n) : OptionalLong.empty(),
                distance ? OptionalDouble.of(n + 0.6) : OptionalDouble.empty());
    }

    private static TransitMenu.View view(Optional<TransitOptions.Here> here, java.util.List<TransitOptions.Option> options,
                                         java.util.function.IntPredicate enough) {
        return new TransitMenu.View(here, options, enough, java.util.List.of(), 0);
    }

    private static String value(String key, int count) {
        var options = new ArrayList<TransitOptions.Option>();
        for (int i = 1; i <= count; i++) {
            options.add(option(i, i != 2, i != 3));
        }
        return TransitMenu.value(key, view(Optional.of(new TransitOptions.Here(STAND, 1)), options, index -> index % 2 == 0));
    }

    @Test
    void fareHasThousandsSeparatorAndRawKeepsDigits() {
        var station = new Station("far", TransitMode.TAXI, "먼 곳", "world", 9, 64, 0, 0, 0, Optional.empty());
        var options = java.util.List.of(new TransitOptions.Option(station, OptionalLong.of(12_500), OptionalDouble.empty()));
        var here = Optional.of(new TransitOptions.Here(STAND, 1));

        assertEquals("12,500", TransitMenu.value("1_fare", view(here, options, i -> true)), "메뉴가 \"원\"을 붙인다 (QA T-UI-012 ②)");
        assertEquals("12500", TransitMenu.value("1_fare_raw", view(here, options, i -> true)));
        assertEquals("12,500", TransitMenu.value("p1_1_fare", view(here, options, i -> true)));
    }

    @Test
    void notNearAnyStationEverythingIsEmptyButKeysAreStillKnown() {
        for (var key : new String[]{"kind", "here_id", "here_name", "1_id", "1_name", "1_fare", "1_fare_raw", "1_distance"}) {
            assertEquals("", TransitMenu.value(key, view(Optional.empty(), java.util.List.of(), i -> true)), key);
        }
        assertEquals("0", TransitMenu.value("count", view(Optional.empty(), java.util.List.of(), i -> true)));
        assertEquals("0", TransitMenu.value("pages", view(Optional.empty(), java.util.List.of(), i -> true)));
        assertEquals("no", TransitMenu.value("enough_1", view(Optional.empty(), java.util.List.of(), i -> true)));
    }

    @Test
    void hereAndSlotValuesFollowTheMenuContract() {
        assertEquals("taxi", value("kind", 3));
        assertEquals("stand_a", value("here_id", 3));
        assertEquals("광장 승강장", value("here_name", 3));
        assertEquals("3", value("count", 3));
        assertEquals("dest1", value("1_id", 3));
        assertEquals("목적지1", value("1_name", 3));
        assertEquals("501", value("1_fare", 3));
        assertEquals("501", value("1_fare_raw", 3));
        assertEquals("", value("2_fare_raw", 3), "요금 미정은 숫자 값도 빈 값");
        assertEquals("2", value("1_distance", 3), "1.6m는 반올림해 2");
        assertEquals("", value("2_fare", 3), "요금 미정은 빈 값");
        assertEquals("", value("3_distance", 3), "거리 없음(버스·기차·다른 월드)은 빈 값");
        assertEquals("", value("4_id", 3), "목적지보다 많은 칸은 빈 값");
        assertEquals("", value("5_name", 3));
    }

    @Test
    void enoughIsAskedPerSlotAndEmptySlotsAreNeverEnough() {
        assertEquals("yes", value("enough_1", 3));
        assertEquals("no", value("enough_2", 3));
        assertEquals("yes", value("enough_3", 3));
        assertEquals("no", value("enough_4", 3), "목적지가 없는 칸");
    }

    @Test
    void pagesAreFiveSlotsEach() {
        assertEquals("1", value("pages", 5));
        assertEquals("2", value("pages", 6));
        assertEquals("dest6", value("p2_1_id", 7));
        assertEquals("dest7", value("p2_2_id", 7));
        assertEquals("", value("p2_3_id", 7));
        assertEquals("no", value("p2_enough_1", 7), "6번째 목적지는 순번 5 (테스트 규칙: 짝수 순번만 충분)");
        assertEquals("yes", value("p2_enough_2", 7));
        assertEquals("", value("p3_1_id", 7));
    }

    @Test
    void unknownKeysReturnNull() {
        for (var key : new String[]{"bogus", "1_bogus", "x_id", "_id", "p_1_id", "pz_1_id", "enough_x", "p2_bogus", "arrival_1_bogus", "taxi_boat_count", "taxi_bus_1_mark"}) {
            assertNull(value(key, 3), key);
        }
    }

    @Test
    void arrivalsShowEachLineAtTheStop() {
        var route = TransitTestNetwork.loop("a", "b");
        var view = new TransitMenu.View(Optional.empty(), java.util.List.of(), i -> true,
                java.util.List.of(new TransitMenu.Arrival(route, true, 2, OptionalLong.of(1500), true),
                        new TransitMenu.Arrival(route, false, 17, OptionalLong.empty(), false)), 0);

        assertEquals("2", TransitMenu.value("arrival_count", view));
        assertEquals("r", TransitMenu.value("arrival_1_id", view));
        assertEquals("yes", TransitMenu.value("arrival_1_enough", view));
        assertEquals("no", TransitMenu.value("arrival_2_enough", view));
        assertEquals("01", TransitMenu.value("arrival_1_number", view));
        assertEquals("yes", TransitMenu.value("arrival_1_here", view));
        assertEquals("북부 순환", TransitMenu.value("arrival_2_line", view));
        assertEquals("17", TransitMenu.value("arrival_2_eta", view));
        assertEquals("no", TransitMenu.value("arrival_2_here", view));
        assertEquals("1,500", TransitMenu.value("arrival_1_fare", view));
        assertEquals("", TransitMenu.value("arrival_2_fare", view));
        assertEquals("", TransitMenu.value("arrival_3_line", view));
    }

    @Test
    void taxiDestinationsAreGroupedByKindAndShowTheCooldown() {
        var stop = new TransitOptions.Option(TransitTestNetwork.stop("bus_a", "world", 5), OptionalLong.of(3510), OptionalDouble.of(5));
        var building = new TransitOptions.Option(new Station("building_06", TransitMode.BUILDING, "시청", "world", 1, 64, 0, 0, 0,
                Optional.empty()), OptionalLong.of(4510), OptionalDouble.of(1));
        var view = new TransitMenu.View(Optional.of(new TransitOptions.Here(STAND, 1)),
                java.util.List.of(option(1, true, true), option(2, true, true), stop, building), index -> index == 2, java.util.List.of(), 252);

        assertEquals("2", TransitMenu.value("taxi_point_count", view));
        assertEquals("dest2", TransitMenu.value("taxi_point_2_id", view));
        assertEquals("no", TransitMenu.value("taxi_point_2_enough", view));
        assertEquals("3,510", TransitMenu.value("taxi_bus_1_fare", view));
        assertEquals("yes", TransitMenu.value("taxi_bus_1_enough", view));
        assertEquals("시청", TransitMenu.value("taxi_building_1_name", view));
        assertEquals("0", TransitMenu.value("taxi_rail_count", view));
        assertEquals("", TransitMenu.value("taxi_rail_1_name", view));
        assertEquals("252", TransitMenu.value("taxi_cooldown", view));
        assertEquals("4분 12초", TransitMenu.value("taxi_cooldown_text", view));
        assertEquals("", TransitMenu.duration(0));
    }
}
