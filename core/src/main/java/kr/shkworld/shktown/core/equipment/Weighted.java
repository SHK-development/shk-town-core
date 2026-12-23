package kr.shkworld.shktown.core.equipment;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.random.RandomGenerator;

/** 확률표에서 하나를 뽑는다. 확률(%)의 합은 100이어야 한다: 원문 표를 잘못 옮기면 읽을 때 드러난다. */
public final class Weighted<T> {
    private static final double TOLERANCE = 1e-6;

    private final Map<T, Double> chances;

    public Weighted(Map<T, Double> chances) {
        this.chances = new LinkedHashMap<>(chances);
        double total = 0;
        for (var entry : this.chances.entrySet()) {
            if (!(entry.getValue() > 0)) {
                throw new IllegalArgumentException("확률은 0보다 커야 합니다: " + entry);
            }
            total += entry.getValue();
        }
        if (Math.abs(total - 100) > TOLERANCE) {
            throw new IllegalArgumentException("확률의 합이 100이 아닙니다: " + total);
        }
    }

    /** 값 → 확률(%). 적은 순서를 유지한다. */
    public Map<T, Double> chances() {
        return java.util.Collections.unmodifiableMap(chances);
    }

    /** 난수를 하나 쓴다. */
    public T roll(RandomGenerator random) {
        double at = random.nextDouble() * 100;
        T last = null;
        for (var entry : chances.entrySet()) {
            last = entry.getKey();
            at -= entry.getValue();
            if (at < 0) {
                return last;
            }
        }
        return last; // 부동소수 끝자리만 남은 경우
    }
}
