package kr.shkworld.shktown.service.phone;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 폰 최근 앱 (UI/UX 2026-12-22): 최대 4개, 다시 열면 맨 앞으로, 저장값의 모르는 이름은 버린다. */
class RecentAppsTest {
    @Test
    void newestFirstAndAtMostFour() {
        var list = List.<String>of();
        for (var app : List.of("수첩", "은행", "연락처", "119", "크레딧")) {
            list = RecentApps.push(list, app);
        }
        assertEquals(List.of("크레딧", "119", "연락처", "은행"), list, "가장 오래된 수첩이 밀려난다");
    }

    @Test
    void reopeningMovesToFrontWithoutDuplicate() {
        assertEquals(List.of("연락처", "수첩", "은행"), RecentApps.push(List.of("수첩", "연락처", "은행"), "연락처"));
    }

    @Test
    void parseDropsUnknownAndDuplicates() {
        assertEquals(List.of("은행", "공무직"), RecentApps.parse("은행,없는앱,은행, 공무직"));
        assertEquals(List.of(), RecentApps.parse(""));
    }

    /** 접속 직후 저장값을 불러오기 전에 연 앱은 저장값보다 앞에 온다. */
    @Test
    void appsOpenedBeforeLoadComeFirst() {
        assertEquals(List.of("택시", "내비", "은행", "수첩"),
                RecentApps.recordedFirst(List.of("택시", "내비"), List.of("은행", "택시", "수첩", "시청")));
    }
}
