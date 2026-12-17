package kr.shkworld.shktown.listener.repair;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 화면에 보이는 확률 문구: 만분율을 군더더기 없는 퍼센트로 쓴다. */
class RepairStationTest {
    @Test
    void formatsBasisPointsAsPercent() {
        assertEquals("50", RepairStation.percent(5000));
        assertEquals("24.5", RepairStation.percent(2450));
        assertEquals("0.5", RepairStation.percent(50));
        assertEquals("0", RepairStation.percent(0));
        assertEquals("100", RepairStation.percent(10_000));
        assertEquals("49.5", RepairStation.percent(4950));
    }
}
