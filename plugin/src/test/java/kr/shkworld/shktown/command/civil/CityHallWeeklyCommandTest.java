package kr.shkworld.shktown.command.civil;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@code /시청 주간 기록} 사용 자격과 인자 (시청 기획서 2.바, T-CORE-041). */
class CityHallWeeklyCommandTest {
    private static final Set<String> VIEWERS = Set.of("mayor", "manager");

    @Test
    void onlyTheMayorManagerAndAdminsMayView() {
        assertTrue(CityHallWeeklyCommand.canView(false, "cityhall", "mayor", "cityhall", VIEWERS));
        assertTrue(CityHallWeeklyCommand.canView(false, "cityhall", "manager", "cityhall", VIEWERS));
        assertFalse(CityHallWeeklyCommand.canView(false, "cityhall", "director", "cityhall", VIEWERS), "2급은 못 본다");
        assertFalse(CityHallWeeklyCommand.canView(false, "police", "mayor", "cityhall", VIEWERS), "다른 기관의 같은 코드");
        assertFalse(CityHallWeeklyCommand.canView(false, "", "", "cityhall", VIEWERS), "공무직이 아닌 시민");
        assertTrue(CityHallWeeklyCommand.canView(true, "", "", "cityhall", VIEWERS), "운영진(대통령·관리자 [임시])");
    }

    @Test
    void thisWeekByDefaultAndLastWeekOnRequest() {
        assertEquals(0, CityHallWeeklyCommand.weeksAgo(new String[]{"주간", "기록"}));
        assertEquals(1, CityHallWeeklyCommand.weeksAgo(new String[]{"주간", "기록", "지난주"}));
        assertEquals(-1, CityHallWeeklyCommand.weeksAgo(new String[]{}));
        assertEquals(-1, CityHallWeeklyCommand.weeksAgo(new String[]{"주간"}));
        assertEquals(-1, CityHallWeeklyCommand.weeksAgo(new String[]{"주간", "기록", "다음주"}));
    }
}
