package kr.shkworld.shktown.command.admin;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 프리셋의 단계를 순서대로 실행한다. 한 단계가 실패하면 즉시 멈추고 이후 단계는 실행하지 않는다.
 *
 * <p>단계는 서버 메인 스레드에서 시작한다. 서버는 명령 안에서 부른 명령을 바깥 명령이 끝난 뒤로 미루고 결과를 늘 성공으로
 * 돌려주므로, 첫 단계는 다음 틱(스케줄러 작업)에 부른다 ({@link kr.shkworld.shktown.service.gm.GmActions}와 같은 이유).
 * 단계가 비동기 작업(DB)을 시작하면 다음 단계가 앞 결과를 보도록 {@link Host#pending}이 0이 될 때까지, 그리고 한 틱 더
 * (끝난 작업이 예약한 메인 스레드 후속이 먼저 돌도록) 기다린 뒤 넘어간다.
 *
 * <p>알려진 한계: 실패를 알 수 있는 것은 명령이 거부(false)되거나 예외가 났을 때, 그리고 단계가 {@link Context#fail}을 부를
 * 때뿐이다. 비동기 명령이 나중에 문구로 "실패"를 알리는 것은 구조적으로 알 수 없다. 그 문구는 단계 출력으로 실행자에게 그대로
 * 보여 준다.
 */
final class DevPresetRunner {
    /** 서버와의 접점 (테스트에서는 가짜). */
    interface Host {
        /** 메인 스레드에서 {@code ticks}틱 뒤에 실행한다. */
        void later(Runnable task, long ticks);

        /** 아직 끝나지 않은 비동기 작업 수 (PlayerTasks.pendingAll). */
        int pending();
    }

    /** 한 단계의 일. 실패는 예외 또는 {@link Context#fail}로 알린다 (다른 스레드에서도 부를 수 있다). */
    interface Action {
        void run(Context context) throws Exception;
    }

    /**
     * @param label       실행자에게 보일 이름 (명령 줄)
     * @param selfAudited 단계 스스로 운영 행위 기록을 남기는가. 아니면 호출자가 단계마다 기록한다
     */
    record Step(String label, boolean selfAudited, Action action) {}

    /** 한 단계의 출력과 실패. 비동기 작업이 쓸 수 있도록 스레드 안전하다. */
    static final class Context {
        private final List<String> output = Collections.synchronizedList(new ArrayList<>());
        private volatile String failure;

        void out(String text) {
            output.add(text);
        }

        /** 첫 실패 사유만 남긴다. */
        synchronized void fail(String reason) {
            if (failure == null) {
                failure = reason;
            }
        }

        String failure() {
            return failure;
        }

        List<String> drain() {
            synchronized (output) {
                var copy = List.copyOf(output);
                output.clear();
                return copy;
            }
        }
    }

    interface Listener {
        /** 단계가 끝났다 (실패면 failure가 있다). {@code number}는 1부터. */
        void stepDone(int number, int total, Step step, List<String> output, String failure);

        /** 모두 끝났거나 멈췄다. {@code ran}은 실행한 단계 수(실패한 단계 포함), {@code ok}가 false면 마지막 단계가 실패. */
        void finished(int ran, int total, boolean ok);
    }

    private final Host host;
    private final List<Step> steps;
    private final long settleTicks;
    private final long timeoutTicks;
    private final Listener listener;

    /**
     * @param settleTicks 단계를 시작한 뒤 비동기 작업이 시작되도록 기다리는 틱 (0 이상)
     * @param timeoutTicks 비동기 작업이 끝나기를 기다리는 최대 틱. 넘으면 그 단계를 실패로 보고 멈춘다
     */
    DevPresetRunner(Host host, List<Step> steps, long settleTicks, long timeoutTicks, Listener listener) {
        this.host = host;
        this.steps = List.copyOf(steps);
        this.settleTicks = Math.max(0, settleTicks);
        this.timeoutTicks = Math.max(1, timeoutTicks);
        this.listener = listener;
    }

    void start() {
        host.later(() -> run(0), 1);
    }

    private void run(int index) {
        if (index >= steps.size()) {
            listener.finished(steps.size(), steps.size(), true);
            return;
        }
        var context = new Context();
        try {
            steps.get(index).action().run(context);
        } catch (Exception | LinkageError error) {
            context.fail(error.getClass().getSimpleName() + ": " + error.getMessage());
        }
        if (context.failure() != null) {
            complete(index, context);
        } else {
            host.later(() -> settle(index, context, 0), settleTicks);
        }
    }

    private void settle(int index, Context context, long waited) {
        if (host.pending() > 0) {
            if (waited >= timeoutTicks) {
                context.fail("비동기 작업이 " + timeoutTicks + "틱 안에 끝나지 않았습니다");
                complete(index, context);
            } else {
                host.later(() -> settle(index, context, waited + 1), 1);
            }
            return;
        }
        host.later(() -> complete(index, context), 1);
    }

    private void complete(int index, Context context) {
        var failure = context.failure();
        listener.stepDone(index + 1, steps.size(), steps.get(index), context.drain(), failure);
        if (failure != null) {
            listener.finished(index + 1, steps.size(), false);
        } else {
            run(index + 1);
        }
    }
}
