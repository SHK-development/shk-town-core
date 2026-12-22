package kr.shkworld.shktown.core.mapsetup;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LocationFileEditTest {
    private static final String FILE = """
            # 설명
            worlds:
              city: world
            points:
              # 정류장
              bus_a: {world: city, x: 1, y: 2, z: 3, note: '옛 자리'}  # 남길 주석
              bank:
                {world: city, x: 4, y: 5, z: 6}
            # 구역 설명
              late: {world: city, x: 7, y: 8, z: 9}

            zones: {}
            """;

    @Test
    void replacingAnEntryLeavesEveryOtherLineAlone() {
        assertEquals(FILE.replace("{world: city, x: 1, y: 2, z: 3, note: '옛 자리'}", "{NEW}"),
                LocationFileEdit.put(FILE, "points", "bus_a", "{NEW}"));
    }

    @Test
    void anEntryWrittenOverTwoLinesBecomesOneLine() {
        assertEquals(FILE.replace("  bank:\n    {world: city, x: 4, y: 5, z: 6}", "  bank: {NEW}"),
                LocationFileEdit.put(FILE, "points", "bank", "{NEW}"));
    }

    @Test
    void aNewEntryGoesAfterTheLastOneOfItsSection() {
        // 섹션 중간에 왼쪽 끝 주석이 있어도 그 아래 항목까지 같은 섹션이다.
        assertEquals(FILE.replace("z: 9}\n", "z: 9}\n  taxi: {NEW}\n"),
                LocationFileEdit.put(FILE, "points", "taxi", "{NEW}"));
    }

    @Test
    void anEmptyOrMissingSectionIsOpened() {
        assertEquals(FILE.replace("zones: {}", "zones:\n  lake: {NEW}"), LocationFileEdit.put(FILE, "zones", "lake", "{NEW}"));
        assertEquals("worlds:\n  a: b\npoints:\n  x: {NEW}\n", LocationFileEdit.put("worlds:\n  a: b\n", "points", "x", "{NEW}"));
    }

    @Test
    void windowsLineEndingsStay() {
        var windows = FILE.replace("\n", "\r\n");
        assertEquals(LocationFileEdit.put(FILE, "points", "bank", "{NEW}").replace("\n", "\r\n"),
                LocationFileEdit.put(windows, "points", "bank", "{NEW}"));
    }

    @Test
    void removingAnEntryKeepsTheRest() {
        assertEquals(FILE.replace("  bank:\n    {world: city, x: 4, y: 5, z: 6}\n", ""),
                LocationFileEdit.remove(FILE, "points", "bank"));
        assertEquals(FILE, LocationFileEdit.remove(FILE, "points", "none"));
    }

    @Test
    void aSectionWrittenOnOneLineIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> LocationFileEdit.put("points: {a: {x: 1}}\n", "points", "a", "{NEW}"));
    }
}
