package kr.shkworld.shktown.listener.parttime;

import kr.shkworld.shktown.core.navigation.NavCategory;
import kr.shkworld.shktown.core.navigation.NavDestinations;
import org.bukkit.Location;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 알바 근무 장소의 내비 목적지 (개발자 주석 "근무 장소 → 내비게이션에 넣기", T-CORE-045). */
class PartTimeNavTest {
    @Test
    void seatsWithALocationBecomePartTimeDestinations() {
        var seats = new LinkedHashMap<String, PartTimeShifts.Seat>();
        seats.put("store", new PartTimeShifts.Seat("편의점 1호점 물류 정리", new Location(null, 10.5, 64, -3.5), "편의점", "1호점",
                "물류 정리"));
        seats.put("repair_counter", new PartTimeShifts.Seat("수리 스테이션 카운터", null, "수리 스테이션", "", "카운터"));
        var entries = PartTimeShifts.navEntries(seats, at -> "world");
        assertEquals(1, entries.size(), "위치가 없는 자리(서 있는 곳에서 근무)는 넣지 않는다");

        var parsed = NavDestinations.parse(entries, "world"::equals);
        assertTrue(parsed.warnings().isEmpty(), parsed.warnings().toString());
        var store = parsed.find("parttime_store").orElseThrow();
        assertEquals("편의점 1호점 물류 정리", store.name());
        assertEquals(NavCategory.PARTTIME, store.category());
        assertEquals("편의점", store.sub());
        assertEquals(10.5, store.x());
        assertEquals(-3.5, store.z());
    }

    @Test
    void aNavigationFileEntryWithTheSameIdWins() {
        var seats = Map.of("store", new PartTimeShifts.Seat("편의점", new Location(null, 0, 64, 0)));
        var entries = new ArrayList<Map<?, ?>>(List.of(Map.of("id", "parttime_store", "name", "운영진이 적은 편의점",
                "category", "parttime", "world", "world", "x", 1, "y", 64, "z", 1)));
        entries.addAll(PartTimeShifts.navEntries(seats, at -> "world"));
        var parsed = NavDestinations.parse(entries, "world"::equals);
        assertEquals("운영진이 적은 편의점", parsed.find("parttime_store").orElseThrow().name());
        assertEquals(1, parsed.size());
    }
}
