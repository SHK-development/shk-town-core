package kr.shkworld.shktown.core.time;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 활동별 시간 배율 (time.yml {@code scale:}). 걸리는 시간(작업 시간·재생성·제한시간·성장)에만 곱하고 보상·가격·확률에는 쓰지 않는다.
 *
 * <p>값을 읽을 때 미리 곱해 두지 않는다. 시간을 쓰는 시점마다 {@link #ticks}·{@link #millis}·{@link #seconds}·{@link #factor}를
 * 거치므로 설정을 다시 읽으면 재시작 없이 다음 사용부터 새 배율이 적용된다. 배율 하나가 빠졌거나 잘못돼도 그 활동만 1.0이다.
 */
public final class TimeScale {
    /** 배율을 둘 수 있는 활동. 앞의 열한 개는 라이센스 ID와 같고, {@code civil-duty}는 공무직 유급 근무 1시간의 길이, 뒤의 넷은 대기시간 하나에만 거는 키다. */
    public static final List<String> ACTIVITIES = List.of("woodcutting", "mining", "fishing", "skinning", "cooking",
            "smelting", "woodworking", "crafting", "recycling", "farming", "appraisal", "civil-duty",
            "vending-regen", "theft-reward", "store-refill", "cityhall-arrival");

    /** 배율의 상한. 이보다 크면 경고하고 1.0이다 (시간 값이 넘치지 않게). */
    public static final double MAX_FACTOR = 100;

    /** 계산 결과의 상한. 시각에 더해도 long이 넘치지 않는 크기다. */
    private static final long MAX_SCALED = Long.MAX_VALUE / 4;

    /** 배율이 모두 1.0인 상태 (파일을 읽기 전, 읽지 못했을 때). */
    public static final TimeScale NONE = new TimeScale(Map.of());

    private final Map<String, Double> factors;

    private TimeScale(Map<String, Double> factors) {
        this.factors = Map.copyOf(factors);
    }

    /** @param warnings 읽으며 만든 경고. 호출자가 한 번 기록한다. */
    public record Parsed(TimeScale scale, List<String> warnings) {}

    /**
     * 설정의 {@code scale} 구간을 읽는다. 구간·키가 빠지면 1.0이고, 0 이하·숫자 아님·모르는 키는 경고하고 1.0이다.
     *
     * @param raw {@code scale} 아래 키-값. 구간이 없으면 null
     */
    public static Parsed parse(Map<String, ?> raw) {
        var warnings = new ArrayList<String>();
        var factors = new HashMap<String, Double>();
        if (raw == null || raw.isEmpty()) {
            warnings.add("scale 구간이 없어 모든 활동의 시간 배율을 1.0으로 씁니다.");
            return new Parsed(NONE, warnings);
        }
        var missing = new ArrayList<String>();
        for (var activity : ACTIVITIES) {
            if (!raw.containsKey(activity)) {
                missing.add(activity);
                continue;
            }
            var value = number(raw.get(activity));
            if (value == null || !(value > 0) || value > MAX_FACTOR) {
                warnings.add("scale." + activity + " 값이 0 초과 " + (long) MAX_FACTOR + " 이하의 숫자가 아니라 1.0으로 씁니다: " + raw.get(activity));
            } else {
                factors.put(activity, value);
            }
        }
        if (!missing.isEmpty()) {
            warnings.add("scale에 없는 활동은 1.0으로 씁니다: " + String.join(", ", missing));
        }
        for (var key : raw.keySet()) {
            if (!ACTIVITIES.contains(key)) {
                warnings.add("scale." + key + "는 알 수 없는 활동이라 무시합니다.");
            }
        }
        return new Parsed(new TimeScale(factors), warnings);
    }

    private static Double number(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof String text) {
            try {
                return Double.parseDouble(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    /** 활동의 배율. 없으면 1.0. */
    public double factor(String activity) {
        return factors.getOrDefault(activity, 1.0);
    }

    /** 틱 단위 시간에 배율을 곱한다. 0이 아니던 값은 최소 1이다 (0이 되어 즉시 끝나지 않게). */
    public int ticks(String activity, int ticks) {
        return (int) Math.min(Integer.MAX_VALUE, scaled(ticks, factor(activity)));
    }

    public long millis(String activity, long millis) {
        return scaled(millis, factor(activity));
    }

    public long seconds(String activity, long seconds) {
        return scaled(seconds, factor(activity));
    }

    static long scaled(long value, double factor) {
        if (value <= 0 || factor == 1.0) {
            return value;
        }
        double result = value * factor;
        return result >= MAX_SCALED ? MAX_SCALED : Math.max(1, Math.round(result));
    }
}
