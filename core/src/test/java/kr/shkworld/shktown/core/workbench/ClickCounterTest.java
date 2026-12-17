package kr.shkworld.shktown.core.workbench;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static kr.shkworld.shktown.core.workbench.ClickCounter.Result.*;
import static org.junit.jupiter.api.Assertions.*;

/** 클릭 조리(도마·믹싱볼, COOK-REQ-010)와 취사용 스토브(COOK-REQ-012)의 순수 규칙, 시간제 취소(COOK-REQ-013)의 집계. */
class ClickCounterTest {
    /** 간격 제한 없이 5번째에 판정하는 카운터. */
    private static ClickCounter five() {
        return new ClickCounter(5, 0);
    }

    @Test
    void fifthReadyClickCompletesAndRestartsFromZero() {
        var counter = five();
        for (int i = 1; i <= 4; i++) {
            assertEquals(COUNTED, counter.click(i, true));
            assertEquals(i, counter.count());
        }
        assertEquals(COMPLETE, counter.click(5, true));
        assertEquals(0, counter.count(), "판정하면 횟수는 0으로 돌아간다");
        assertEquals(1, counter.completed());
    }

    @Test
    void clicksWithoutIngredientsDoNotCount() {
        var counter = five();
        counter.click(1, true);
        counter.click(2, true);
        assertEquals(BLOCKED, counter.click(3, false));
        assertEquals(BLOCKED, counter.click(4, false));
        assertEquals(2, counter.count(), "재료가 모자란 클릭은 횟수를 늘리지 않고 이미 센 횟수도 지우지 않는다");
        // 다시 갖춰지면 이어서 센다: 5번째 정상 클릭에 판정
        assertEquals(COUNTED, counter.click(5, true));
        assertEquals(COUNTED, counter.click(6, true));
        assertEquals(COMPLETE, counter.click(7, true));
    }

    @Test
    void sameRoundCannotCompleteTwice() {
        var counter = five();
        for (int i = 1; i <= 5; i++) {
            counter.click(i, true);
        }
        // 판정 직후 곧바로 들어온 다음 클릭은 새 회차의 1번째일 뿐이다
        assertEquals(COUNTED, counter.click(6, true));
        assertEquals(1, counter.count());
        assertEquals(1, counter.completed());
    }

    @Test
    void tooFastClicksAreIgnored() {
        var counter = new ClickCounter(5, 2);
        assertEquals(COUNTED, counter.click(100, true));
        assertEquals(TOO_FAST, counter.click(100, true), "같은 틱의 중복 이벤트");
        assertEquals(TOO_FAST, counter.click(101, true));
        assertEquals(COUNTED, counter.click(102, true));
        assertEquals(2, counter.count());
    }

    @Test
    void blockedClickStillStartsTheGap() {
        var counter = new ClickCounter(5, 2);
        assertEquals(BLOCKED, counter.click(10, false));
        assertEquals(TOO_FAST, counter.click(11, true));
    }

    @Test
    void newSessionStartsFromZeroAfterCancel() {
        var first = five();
        first.click(1, true);
        first.click(2, true);
        // 취소·접속 종료로 세션이 버려지면 새 세션은 새 카운터다 (클릭 수를 이어받지 않는다)
        var second = five();
        assertEquals(0, second.count());
        first.reset();
        assertEquals(0, first.count());
    }

    @Test
    void rejectsInvalidSettings() {
        assertThrows(IllegalArgumentException.class, () -> new ClickCounter(0, 0));
        assertThrows(IllegalArgumentException.class, () -> new ClickCounter(5, -1));
    }

    @Test
    void stationClickSettingsAreValidated() {
        var board = new Station("board", "도마", "cooking", 0, Recipe.ANY_RANK, 0, 1, Set.of(), 5, 2);
        assertTrue(board.clickCooking());
        assertFalse(new Station("pot", "냄비", "cooking", 0, Recipe.ANY_RANK, 0, 1, Set.of()).clickCooking());
        assertThrows(IllegalArgumentException.class,
                () -> new Station("bad", null, "cooking", 0, Recipe.ANY_RANK, 0, 1, Set.of(), -1, 0));
    }

    @Test
    void stoveReturnsAddToOutputsOnlyOnSuccessItems() {
        var set = new Recipe("rice_bowl_set", "정식", "cooking", 3, Map.of("main", 1, "side", 1, "bowl", 1),
                Map.of("set", 1), 6, 70, 2, 1, List.of(), 0, Optional.empty(), true, List.of(), 0,
                Optional.empty(), Optional.empty(), Map.of("bowl", 1));
        assertEquals(Map.of("bowl", 1), set.returns());
        assertEquals(Map.of("set", 1, "bowl", 1), set.successItems(), "공간 확인과 지급에 결과물과 반환 그릇을 함께 쓴다");
        assertEquals(Map.of("set", 1), set.maxOutputs(), "반환은 결과물이 아니다");
        assertEquals(Map.of("main", 1, "side", 1, "bowl", 1), set.inputs(), "반환 그릇은 재료 목록과 별개다");
    }

    @Test
    void returnsMergeWithSameOutputItemAndDefaultToNone() {
        var plain = new Recipe("a", null, "cooking", 3, Map.of("x", 1), Map.of("y", 2), 7, 70, 1, 1, List.of(), 0,
                Optional.empty(), true);
        assertEquals(Map.of(), plain.returns());
        assertEquals(plain.maxOutputs(), plain.successItems());
        var merged = new Recipe("b", null, "cooking", 3, Map.of("x", 1), Map.of("bowl", 2), 7, 70, 1, 1, List.of(), 0,
                Optional.empty(), true, List.of(), 0, Optional.empty(), Optional.empty(), Map.of("bowl", 1));
        assertEquals(Map.of("bowl", 3), merged.successItems());
        assertThrows(IllegalArgumentException.class, () -> new Recipe("c", null, "cooking", 3, Map.of("x", 1),
                Map.of("y", 1), 7, 70, 1, 1, List.of(), 0, Optional.empty(), true, List.of(), 0, Optional.empty(),
                Optional.empty(), Map.of("bowl", 0)));
    }

    @Test
    void cancellingATimedCycleCountsNothing() {
        // COOK-REQ-013: 시간제 조리대에서 주기 도중 취소하면 판정·집계가 없다 (재료·석탄은 판정 순간에만 움직이므로 그대로다)
        var recipe = new Recipe("a", null, "cooking", 3, Map.of("x", 1), Map.of("y", 1), 7, 70, 1, 1, List.of(), 0,
                Optional.empty(), true);
        var production = new Production();
        production.select(recipe, 140);
        production.start();
        production.advance(100);
        production.stop(StopReason.STOPPED);
        assertEquals(Production.State.STOPPED, production.state());
        assertEquals(0, production.produced());
        assertEquals(0, production.failed());
        assertTrue(production.lastSuccess().isEmpty());
        assertEquals(0, production.elapsedTicks(), "진행 중인 주기는 버린다");
    }
}
