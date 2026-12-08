package kr.shkworld.shktown.platform.task;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BusyMarksTest {
    private final UUID player = UUID.randomUUID();

    @Test
    void overlappingTasksKeepPlayerBusyUntilTheLastOneEnds() {
        // Arrange: 승급 작업이 진행 중인데 같은 플레이어의 낚시 보상 저장이 시작된 상황
        var marks = new BusyMarks();
        marks.mark(player);
        marks.mark(player);

        // Act: 먼저 끝난 작업이 표시를 푼다
        marks.unmark(player);

        // Assert: 남은 작업이 있으므로 여전히 처리 중이다 (Set이면 여기서 풀려 버린다)
        assertTrue(marks.busy(player));
        marks.unmark(player);
        assertFalse(marks.busy(player));
    }

    @Test
    void extraUnmarkDoesNotGoNegative() {
        var marks = new BusyMarks();
        marks.unmark(player);
        marks.mark(player);

        assertTrue(marks.busy(player), "표시 없이 푼 기록이 다음 작업을 지우면 안 된다");
    }

    @Test
    void playersAreIndependent() {
        var marks = new BusyMarks();
        marks.mark(player);

        assertFalse(marks.busy(UUID.randomUUID()));
    }
}
