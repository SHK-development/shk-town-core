package kr.shkworld.shktown.service.parttime;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 알바 현황 줄의 시설·지점 표시 (QA 18회차 참고 ③: 지점 없는 수리 좌석에 공백 두 칸). */
class PartTimeBoardTest {
    @Test
    void placeJoinsBranchOnlyWhenPresent() {
        assertEquals("편의점 1호점", PartTimeBoard.place("편의점", "1호점"));
        assertEquals("수리 스테이션", PartTimeBoard.place("수리 스테이션", ""));
        assertEquals("수리 스테이션", PartTimeBoard.place("수리 스테이션", " "));
        assertEquals("수리 스테이션", PartTimeBoard.place("수리 스테이션", null));
    }
}
