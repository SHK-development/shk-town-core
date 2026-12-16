package kr.shkworld.shktown.core.cityhall;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 시청 도움 요청 목록 (POL-053): 중복 등록은 처음 시각을 유지하고, 목록은 오래된 요청부터. */
class HelpRequestsTest {
    private final UUID a = UUID.randomUUID();
    private final UUID b = UUID.randomUUID();

    @Test
    void duplicateRequestKeepsTheFirstTime() {
        var requests = new HelpRequests();
        assertInstanceOf(HelpRequests.Registered.Added.class, requests.register(a, "A", 1_000));
        var again = requests.register(a, "A", 9_000);
        var already = assertInstanceOf(HelpRequests.Registered.Already.class, again);
        assertEquals(1_000, already.request().requestedAt(), "다시 요청해도 순서가 뒤로 밀리지 않는다");
        assertEquals(1, requests.size());
    }

    @Test
    void listIsOldestFirstAndRemoveWorks() {
        var requests = new HelpRequests();
        requests.register(b, "B", 2_000);
        requests.register(a, "A", 1_000);
        assertEquals(a, requests.list().getFirst().playerId());
        assertTrue(requests.remove(a));
        assertFalse(requests.remove(a), "두 번 지워도 문제없다");
        assertEquals(1, requests.list().size());
        assertTrue(requests.get(a).isEmpty());
    }
}
