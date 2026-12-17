package kr.shkworld.shktown.core.transit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import kr.shkworld.shktown.core.transit.Terrain.Cell;
import org.junit.jupiter.api.Test;

class SafeSpotsTest {
    /** 기본은 공기. 지정한 칸만 다르다. */
    private static final class Column implements Terrain {
        final Map<Integer, Cell> cells = new HashMap<>();
        Cell fallback = Cell.PASSABLE;

        Column set(int y, Cell cell) {
            cells.put(y, cell);
            return this;
        }

        @Override
        public Cell cell(int x, int y, int z) {
            return cells.getOrDefault(y, fallback);
        }
    }

    @Test
    void standsAtTheRequestedHeightWhenGroundIsSolidAndTwoCellsAreFree() {
        var terrain = new Column().set(63, Cell.SOLID);

        assertEquals(Optional.of(new SafeSpots.Spot(5, 64, 7)), SafeSpots.find(terrain, 5, 64, 7, 3));
    }

    @Test
    void movesUpWhenTheRequestedCellIsInsideABlock() {
        var terrain = new Column().set(63, Cell.SOLID).set(64, Cell.SOLID).set(65, Cell.SOLID);

        assertEquals(66, SafeSpots.find(terrain, 0, 64, 0, 4).orElseThrow().y());
    }

    @Test
    void movesDownToTheGroundInsteadOfFalling() {
        var terrain = new Column().set(62, Cell.SOLID); // 요청 높이 64의 발밑(63)은 공기

        assertEquals(63, SafeSpots.find(terrain, 0, 64, 0, 3).orElseThrow().y());
    }

    @Test
    void refusesWhenOnlyAirBelowWithinRange() {
        var terrain = new Column(); // 전부 공기: 낙하

        assertEquals(Optional.empty(), SafeSpots.find(terrain, 0, 64, 0, 3));
    }

    @Test
    void refusesHazardousFloorFeetOrHead() {
        assertEquals(Optional.empty(), SafeSpots.find(new Column().set(63, Cell.HAZARD), 0, 64, 0, 0), "용암·선인장 위");
        assertEquals(Optional.empty(), SafeSpots.find(new Column().set(63, Cell.SOLID).set(64, Cell.HAZARD), 0, 64, 0, 0), "발 칸이 불·액체");
        assertEquals(Optional.empty(), SafeSpots.find(new Column().set(63, Cell.SOLID).set(65, Cell.SOLID), 0, 64, 0, 0), "머리 칸이 막힘(질식)");
    }

    @Test
    void prefersTheRequestedHeightOverNearbyAlternatives() {
        var terrain = new Column().set(63, Cell.SOLID).set(62, Cell.SOLID);

        assertEquals(64, SafeSpots.find(terrain, 0, 64, 0, 3).orElseThrow().y());
    }

    @Test
    void outsideWorldHeightIsHazard() {
        var terrain = new Column();
        terrain.fallback = Cell.HAZARD;

        assertEquals(Optional.empty(), SafeSpots.find(terrain, 0, 64, 0, 5));
    }
}
