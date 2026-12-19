package kr.shkworld.shktown.service.health;

import kr.shkworld.shktown.config.health.HealthConfig.Spot;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HospitalChoiceTest {
    private static Spot spot(String world, double x) {
        return new Spot(world, x, 64, 0, 0, 0);
    }

    private static final Set<String> LOADED = Set.of("main", "island_a", "island_b");

    private static Optional<Spot> choose(List<Spot> hospitals, String deathWorld, double x, String fallback) {
        return HospitalChoice.choose(hospitals, deathWorld, x, 64, 0, fallback, LOADED::contains);
    }

    @Test
    void picksTheNearestHospitalInTheDeathWorld() {
        var hospitals = List.of(spot("main", 0), spot("main", 100), spot("island_a", 5));
        assertEquals(spot("main", 100), choose(hospitals, "main", 70, "island_a").orElseThrow());
        assertEquals(spot("main", 0), choose(hospitals, "main", 10, "").orElseThrow());
        assertEquals(spot("island_a", 5), choose(hospitals, "island_a", 1000, "main").orElseThrow(), "같은 월드가 먼저");
    }

    @Test
    void tieGoesToTheEarlierEntry() {
        var hospitals = List.of(spot("main", -10), spot("main", 10));
        assertEquals(spot("main", -10), choose(hospitals, "main", 0, "").orElseThrow());
    }

    @Test
    void worldWithoutHospitalUsesTheFirstHospitalOfTheFallbackWorld() {
        var hospitals = List.of(spot("island_a", 1), spot("main", 50), spot("main", 10));
        assertEquals(spot("main", 50), choose(hospitals, "island_b", 0, "main").orElseThrow(), "설정 순서가 가장 앞선 곳");
    }

    @Test
    void fallsBackToWorldSpawnWhenNoFallbackIsUsable() {
        var hospitals = List.of(spot("main", 10));
        assertTrue(choose(hospitals, "island_b", 0, "").isEmpty(), "대체 월드 미설정");
        assertTrue(choose(hospitals, "island_b", 0, "  ").isEmpty(), "공백만 있는 설정");
        assertTrue(choose(hospitals, "island_b", 0, "island_a").isEmpty(), "대체 월드에 병원이 없다");
        assertTrue(choose(hospitals, "island_b", 0, "gone").isEmpty(), "대체 월드가 불러와지지 않았다");
        assertTrue(choose(List.of(), "island_b", 0, "main").isEmpty(), "병원이 하나도 없다");
        assertTrue(choose(List.of(spot("gone", 0)), "island_b", 0, "gone").isEmpty(), "병원은 있어도 월드가 없다");
    }
}
