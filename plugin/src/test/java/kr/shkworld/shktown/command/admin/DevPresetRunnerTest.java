package kr.shkworld.shktown.command.admin;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.PriorityQueue;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 프리셋 단계 실행기: 순서, 첫 실패에서 멈춤, 비동기 완료 대기. */
class DevPresetRunnerTest {
    /** 틱을 흉내 내는 스케줄러. */
    static final class FakeHost implements DevPresetRunner.Host {
        private record Task(long at, long order, Runnable run) {}

        final AtomicInteger pending = new AtomicInteger();
        private final PriorityQueue<Task> queue = new PriorityQueue<>(
                java.util.Comparator.comparingLong(Task::at).thenComparingLong(Task::order));
        long now;
        private long order;

        @Override
        public void later(Runnable task, long ticks) {
            queue.add(new Task(now + ticks, order++, task));
        }

        @Override
        public int pending() {
            return pending.get();
        }

        void runAll() {
            int guard = 0;
            while (!queue.isEmpty()) {
                var task = queue.poll();
                now = task.at();
                task.run().run();
                if (++guard > 10_000) {
                    throw new AssertionError("끝나지 않는 실행");
                }
            }
        }
    }

    private final FakeHost host = new FakeHost();
    private final List<String> events = new ArrayList<>();
    private String failureSeen;
    private Boolean finishedOk;
    private int finishedRan = -1;

    private final DevPresetRunner.Listener listener = new DevPresetRunner.Listener() {
        @Override
        public void stepDone(int number, int total, DevPresetRunner.Step step, List<String> output, String failure) {
            events.add("done " + number + "/" + total + " " + step.label() + (output.isEmpty() ? "" : " " + output)
                    + (failure == null ? "" : " FAIL " + failure));
            if (failure != null) {
                failureSeen = failure;
            }
        }

        @Override
        public void finished(int ran, int total, boolean ok) {
            finishedRan = ran;
            finishedOk = ok;
        }
    };

    private DevPresetRunner.Step step(String label, DevPresetRunner.Action action) {
        return new DevPresetRunner.Step(label, false, context -> {
            events.add("run " + label);
            action.run(context);
        });
    }

    private void run(List<DevPresetRunner.Step> steps) {
        new DevPresetRunner(host, steps, 2, 5, listener).start();
        host.runAll();
    }

    @Test
    void runsEveryStepInOrderAndReportsSuccess() {
        run(List.of(step("a", context -> context.out("hi")), step("b", context -> {}), step("c", context -> {})));
        assertEquals(List.of("run a", "done 1/3 a [hi]", "run b", "done 2/3 b", "run c", "done 3/3 c"), events);
        assertEquals(Boolean.TRUE, finishedOk);
        assertEquals(3, finishedRan);
        assertNull(failureSeen);
    }

    @Test
    void stopsAtTheFirstRejectedStepAndNeverRunsTheRest() {
        run(List.of(step("a", context -> {}), step("b", context -> context.fail("거부됨")), step("c", context -> {})));
        assertEquals(List.of("run a", "done 1/3 a", "run b", "done 2/3 b FAIL 거부됨"), events);
        assertEquals(Boolean.FALSE, finishedOk);
        assertEquals(2, finishedRan, "실패한 단계까지 실행");
        assertEquals("거부됨", failureSeen);
    }

    @Test
    void anExceptionIsAFailureWithItsMessage() {
        run(List.of(step("a", context -> {
            throw new IllegalStateException("터짐");
        }), step("b", context -> {})));
        assertEquals(Boolean.FALSE, finishedOk);
        assertTrue(failureSeen.contains("IllegalStateException") && failureSeen.contains("터짐"), failureSeen);
        assertTrue(events.stream().noneMatch(e -> e.startsWith("run b")));
    }

    @Test
    void waitsForAsyncWorkAndTreatsItsFailureAsTheStepFailure() {
        // 목적: 앞 단계의 비동기 작업(DB)이 끝나기 전에 다음 단계를 시작하지 않고, 그 작업이 알린 실패도 잡는다.
        var asyncFailure = new AtomicInteger();
        run(List.of(step("db", context -> {
            host.pending.incrementAndGet();
            host.later(() -> {
                asyncFailure.incrementAndGet();
                context.fail("DB 오류");
                host.pending.decrementAndGet();
            }, 3);
        }), step("next", context -> {})));
        assertEquals(1, asyncFailure.get());
        assertEquals(List.of("run db", "done 1/2 db FAIL DB 오류"), events, "다음 단계는 실행하지 않는다");
        assertEquals(Boolean.FALSE, finishedOk);
    }

    @Test
    void asyncWorkThatFinishesInTimeLetsTheNextStepSeeItsResult() {
        var done = new boolean[1];
        run(List.of(step("db", context -> {
            host.pending.incrementAndGet();
            host.later(() -> {
                done[0] = true;
                context.out("삭제 3건");
                host.pending.decrementAndGet();
            }, 3);
        }), step("next", context -> context.out("앞 결과 " + done[0]))));
        assertEquals(List.of("run db", "done 1/2 db [삭제 3건]", "run next", "done 2/2 next [앞 결과 true]"), events);
        assertEquals(Boolean.TRUE, finishedOk);
    }

    @Test
    void asyncWorkThatNeverFinishesTimesOutAsAFailure() {
        run(List.of(step("db", context -> host.pending.incrementAndGet()), step("next", context -> {})));
        assertEquals(Boolean.FALSE, finishedOk);
        assertTrue(failureSeen.contains("5틱"), failureSeen);
        assertTrue(events.stream().noneMatch(e -> e.startsWith("run next")));
    }

    @Test
    void noStepsFinishImmediatelyAsSuccess() {
        run(List.of());
        assertEquals(Boolean.TRUE, finishedOk);
        assertEquals(0, finishedRan);
    }
}
