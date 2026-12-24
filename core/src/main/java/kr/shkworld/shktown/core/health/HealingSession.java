package kr.shkworld.shktown.core.health;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 플레이어 한 명의 치료 상태 (VITAL-REQ-005~007): 지금 쓰는 중인 아이템 하나와 지속 회복 여러 개. 체력 값과 아이템 차감은
 * 호출자(서비스)가 맡고, 이 클래스는 시간과 규칙만 계산한다. 메인 스레드가 바꾸고 다른 스레드는 {@link #status}만 읽으므로
 * 모든 메서드를 같은 잠금으로 막는다.
 *
 * <ul>
 *   <li>사용은 한 번에 하나다. 정해진 시간이 지나면 {@link #poll}이 {@link Completed}를 한 번 돌려주고, 그때 호출자가 아이템을
 *       한 개 차감하고 체력을 적용한다. 그 전에 {@link #cancelUse}·{@link #faint}로 끝나면 차감할 것이 없다.
 *   <li>지속 회복은 아이템 종류마다 따로 시간을 센다. 같은 종류를 다시 쓰면 남은 시간에 그 종류의 지속 시간을 더하고, 종류가
 *       다르면 겹친 구간에서만 초당 회복량을 합친다 (붕대 2 + 구급상자 4 = 6).
 *   <li>지속 회복이 상한(70%)에 닿으면 모두 지우고 남은 시간은 이월하지 않는다. 주사기는 지속 회복과 상관없이 쓸 수 있다.
 * </ul>
 */
public final class HealingSession {
    private static final double EPS = 1e-9;
    private static final double TICKS_PER_SECOND = 20.0;

    public enum StartResult {
        STARTED,
        /** 이미 다른 아이템을 쓰는 중이다. */
        BUSY,
        /** 체력이 이미 상한 이상이라 쓸 필요가 없다 (소모 없음). */
        NOT_NEEDED,
        UNKNOWN
    }

    /** {@link #poll}이 돌려주는 사용 시간 종료 결과. */
    public sealed interface Result permits Completed, Rejected {}

    /** 사용 시간이 끝났다. 호출자는 아이템 한 개를 차감하고 {@code health}로 체력을 맞춘다. */
    public record Completed(String kind, double health) implements Result {}

    /** 사용 시간이 끝났지만 그사이 체력이 올라 더 쓸 수 없게 됐다 (소모 없음). */
    public record Rejected(String kind) implements Result {}

    /** 화면용 읽기 값 (HUD 연결용). 남은 시간이 없으면 0. */
    public record Status(String useKind, double useSeconds, double useRemainingSeconds,
                         Map<String, Double> overTimeRemainingSeconds, double perSecond) {
        public boolean using() {
            return useKind != null;
        }

        public boolean healing() {
            return !overTimeRemainingSeconds.isEmpty();
        }
    }

    /**
     * 지금 보여 줄 진행 정도. 쓰는 중이면 그 아이템, 아니면 가장 오래 남은 지속 회복이다.
     *
     * @param using 아이템을 쓰는 중이면 true, 지속 회복이면 false
     * @param ratio 지난 만큼 (0~1)
     */
    public record Progress(boolean using, double ratio, double remainingSeconds) {}

    private static final class Lane {
        final HealingKind kind;
        double remaining;
        /** 막대의 전체 길이. 같은 아이템을 다시 써서 시간이 늘면 늘어난 시간부터 다시 센다. */
        double total;

        Lane(HealingKind kind, double remaining) {
            this.kind = kind;
            this.remaining = remaining;
            this.total = remaining;
        }
    }

    private final HealingRules rules;
    private HealingKind using;
    private long useStartTick;
    private long useTicks;
    private final Map<String, Lane> lanes = new LinkedHashMap<>();

    public HealingSession(HealingRules rules) {
        this.rules = rules;
    }

    /** 사용을 시작한다. 시작할 수 없으면 아무것도 바꾸지 않는다. */
    public synchronized StartResult start(String kind, double health, int max, long nowTick) {
        var found = rules.kind(kind);
        if (found.isEmpty()) {
            return StartResult.UNKNOWN;
        }
        if (using != null) {
            return StartResult.BUSY;
        }
        if (!found.get().usable(health, rules.baseMax(), max)) {
            return StartResult.NOT_NEEDED;
        }
        using = found.get();
        useStartTick = nowTick;
        useTicks = Math.round(using.useSeconds() * TICKS_PER_SECOND);
        return StartResult.STARTED;
    }

    /** 사용 시간이 끝났으면 결과를 한 번 돌려주고 사용 상태를 지운다. 진행 중이거나 쓰는 것이 없으면 비어 있다. */
    public synchronized Optional<Result> poll(long nowTick, double health, int max) {
        if (using == null || nowTick - useStartTick < useTicks) {
            return Optional.empty();
        }
        var kind = using;
        using = null;
        if (!kind.usable(health, rules.baseMax(), max)) {
            return Optional.of(new Rejected(kind.name()));
        }
        if (kind.overTime()) {
            lanes.merge(kind.name(), new Lane(kind, kind.rule().seconds()), (old, added) -> {
                old.remaining += added.remaining; // 같은 아이템을 다시 쓰면 남은 시간에 지속 시간을 더한다
                old.total = old.remaining;
                return old;
            });
            return Optional.of(new Completed(kind.name(), health));
        }
        return Optional.of(new Completed(kind.name(), kind.instant(health, rules.baseMax(), max)));
    }

    /** 사용을 취소한다 (인벤토리·창·손에 든 아이템 변경 등). 지속 회복은 그대로다. 쓰는 중이었으면 true. */
    public synchronized boolean cancelUse() {
        boolean was = using != null;
        using = null;
        return was;
    }

    /** 기절·사망: 사용을 취소하고 지속 회복을 모두 지운다 (VITAL-REQ-002·006). */
    public synchronized void faint() {
        using = null;
        lanes.clear();
    }

    /**
     * 지속 회복을 {@code seconds}만큼 진행한 뒤의 체력. 겹친 구간은 두 초당 회복량을 합친다. 체력이 상한에 닿으면 지속 회복을
     * 모두 지운다 (남은 시간은 이월하지 않는다). 이미 상한 이상이면 체력을 깎지 않고 지속 회복만 지운다.
     */
    public synchronized double advance(double health, double seconds, int max) {
        if (lanes.isEmpty() || !(seconds > 0)) {
            return health;
        }
        double cap = Double.MAX_VALUE;
        for (var lane : lanes.values()) {
            cap = Math.min(cap, lane.kind.cap(rules.baseMax(), max));
        }
        if (health >= cap - EPS) {
            lanes.clear();
            return health;
        }
        double healed = 0;
        double window = seconds;
        while (window > EPS && !lanes.isEmpty()) {
            double slice = window;
            double rate = 0;
            for (var lane : lanes.values()) {
                slice = Math.min(slice, lane.remaining);
                rate += lane.kind.ratePerSecond();
            }
            healed += rate * slice;
            window -= slice;
            for (var lane : new ArrayList<>(lanes.values())) {
                lane.remaining -= slice;
                if (lane.remaining <= EPS) {
                    lanes.remove(lane.kind.name());
                }
            }
        }
        double result = health + healed;
        if (result >= cap - EPS) {
            lanes.clear();
            return cap; // 부동소수 누적으로 상한 바로 아래(69.9999…)에 멈추면 다시 "쓸 수 있음"이 되어 아이템만 소모된다 (QA 2026-12-20)
        }
        return result;
    }

    public synchronized boolean using() {
        return using != null;
    }

    public synchronized boolean healing() {
        return !lanes.isEmpty();
    }

    /** 쓰는 중도 지속 회복도 없는가 (서비스가 상태를 버려도 되는지). */
    public synchronized boolean idle() {
        return using == null && lanes.isEmpty();
    }

    public synchronized Optional<String> usingKind() {
        return Optional.ofNullable(using).map(HealingKind::name);
    }

    /** 진행 막대에 보일 값. 쓰는 중도 지속 회복도 아니면 비어 있다. */
    public synchronized Optional<Progress> progress(long nowTick) {
        if (using != null) {
            double ratio = useTicks <= 0 ? 1 : Math.min(1, (nowTick - useStartTick) / (double) useTicks);
            return Optional.of(new Progress(true, ratio, using.useSeconds() * (1 - ratio)));
        }
        return lanes.values().stream().max(java.util.Comparator.comparingDouble(lane -> lane.remaining))
                .map(lane -> new Progress(false, 1 - lane.remaining / lane.total, lane.remaining));
    }

    public synchronized Status status(long nowTick) {
        var remaining = new LinkedHashMap<String, Double>();
        double perSecond = 0;
        for (var lane : lanes.values()) {
            remaining.put(lane.kind.name(), lane.remaining);
            perSecond += lane.kind.ratePerSecond();
        }
        if (using == null) {
            return new Status(null, 0, 0, Map.copyOf(remaining), perSecond);
        }
        double left = Math.max(0, useTicks - (nowTick - useStartTick)) / TICKS_PER_SECOND;
        return new Status(using.name(), using.useSeconds(), left, Map.copyOf(remaining), perSecond);
    }
}
