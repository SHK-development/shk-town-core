package kr.shkworld.shktown.core.market;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayDeque;

/**
 * 상품 하나의 시세·재고 이력(메모리)과 화면 표시값 계산. 스레드에 안전하지 않으므로 갱신은 한 곳에서만 하고,
 * 다른 스레드에는 {@link #view}가 돌려주는 불변 값을 넘긴다.
 */
public final class PriceSeries {
    public static final int POINTS = 24;
    private static final String PENDING = "집계 중";

    /** 가격은 플레이어와 무관하게 계산할 수 없으면 {@code null}. */
    public record Sample(long time, BigDecimal buy, BigDecimal sell, long stock) {}

    public enum Field {
        BUY("buy", "원"), SELL("sell", "원"), STOCK("stock", "");

        private final String id;
        private final String unit;

        Field(String id, String unit) {
            this.id = id;
            this.unit = unit;
        }

        private BigDecimal of(Sample sample) {
            return switch (this) {
                case BUY -> sample.buy();
                case SELL -> sample.sell();
                case STOCK -> BigDecimal.valueOf(sample.stock());
            };
        }
    }

    public enum Window {
        DAY("24h", Duration.ofHours(24)), WEEK("7d", Duration.ofDays(7)), MONTH("30d", Duration.ofDays(30));

        private final String id;
        private final Duration length;

        Window(String id, Duration length) {
            this.id = id;
            this.length = length;
        }

        public Duration length() {
            return length;
        }
    }

    /** 계산이 끝난 표시값. 비어 있는 값은 {@code null}. */
    public static final class View {
        private static final View EMPTY = new View();
        private final BigDecimal[] changes = new BigDecimal[Field.values().length];
        private final BigDecimal[][][] points = new BigDecimal[Field.values().length][Window.values().length][POINTS];

        /** 현재 값 - 24시간 전 값. 둘 중 하나가 없으면 {@code null}. */
        public BigDecimal change(Field field) {
            return changes[field.ordinal()];
        }

        /** {@code index}번째 구간(0이 가장 오래됨)의 마지막 값. 기록이 없으면 {@code null}. */
        public BigDecimal point(Field field, Window window, int index) {
            return points[field.ordinal()][window.ordinal()][index];
        }
    }

    private final ArrayDeque<Sample> samples = new ArrayDeque<>();

    /** 시간 순서대로 넣는다. */
    public void add(Sample sample) {
        samples.addLast(sample);
    }

    public void prune(long before) {
        while (!samples.isEmpty() && samples.peekFirst().time() < before) {
            samples.removeFirst();
        }
    }

    /**
     * @param interval 기록 주기. 24시간 전 값은 그 시각에서 한 주기 안의 가장 가까운 기록, 현재 값은 두 주기 안의
     *                 마지막 기록만 인정한다.
     */
    public View view(long now, Duration interval) {
        var view = new View();
        var step = interval.toMillis();
        var target = now - Window.DAY.length.toMillis();
        Sample past = null;
        for (var sample : samples) {
            if (Math.abs(sample.time() - target) <= step
                    && (past == null || Math.abs(sample.time() - target) < Math.abs(past.time() - target))) {
                past = sample;
            }
            for (var window : Window.values()) {
                var start = now - window.length.toMillis();
                if (sample.time() <= start || sample.time() > now) {
                    continue;
                }
                var index = (int) Math.min(POINTS - 1, (sample.time() - start - 1) * POINTS / window.length.toMillis());
                for (var field : Field.values()) {
                    view.points[field.ordinal()][window.ordinal()][index] = field.of(sample);
                }
            }
        }
        var current = samples.peekLast();
        if (past != null && current != null && now - current.time() <= 2 * step) {
            for (var field : Field.values()) {
                if (field.of(current) != null && field.of(past) != null) {
                    view.changes[field.ordinal()] = field.of(current).subtract(field.of(past));
                }
            }
        }
        return view;
    }

    /**
     * placeholder 종류별 문자열. {@code change-<값>}, {@code trend-<값>}, {@code hist-<값>-<기간>-<0..23>}
     * (값 = buy|sell|stock, 기간 = 24h|7d|30d). 이 형식이 아니면 {@code null}.
     *
     * @param view 이력이 없으면 {@code null}
     */
    public static String text(View view, String kind) {
        var parts = kind.split("-");
        if (parts.length < 2) {
            return null;
        }
        Field field = null;
        for (var candidate : Field.values()) {
            if (candidate.id.equals(parts[1])) {
                field = candidate;
            }
        }
        if (field == null) {
            return null;
        }
        var shown = view == null ? View.EMPTY : view;
        if (parts.length == 2 && parts[0].equals("change")) {
            var change = shown.change(field);
            if (change == null) {
                return PENDING;
            }
            var format = new java.text.DecimalFormat("+#,##0.##;-#,##0.##",
                    java.text.DecimalFormatSymbols.getInstance(java.util.Locale.US));
            return (change.signum() == 0 ? "0" : format.format(change)) + field.unit;
        }
        if (parts.length == 2 && parts[0].equals("trend")) {
            var change = shown.change(field);
            if (change == null) {
                return "pending";
            }
            return change.signum() > 0 ? "up" : change.signum() < 0 ? "down" : "same";
        }
        if (parts.length == 4 && parts[0].equals("hist")) {
            for (var window : Window.values()) {
                if (window.id.equals(parts[2]) && parts[3].matches("[0-9]{1,2}") && Integer.parseInt(parts[3]) < POINTS) {
                    var value = shown.point(field, window, Integer.parseInt(parts[3]));
                    return value == null ? "" : value.stripTrailingZeros().toPlainString();
                }
            }
        }
        return null;
    }
}
