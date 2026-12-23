package kr.shkworld.shktown.core.equipment;

import java.math.BigDecimal;
import java.util.random.RandomGenerator;

/**
 * 인첸트·개조서 효과의 수치. 고정값({@code 5})이나 범위({@code 3~5})이고, 범위면 붙일 때 한 번 뽑아 장비에 그 값을 남긴다. 뽑는 간격은
 * 적힌 소수 자릿수를 따른다: {@code 3~5}는 3·4·5, {@code 0.01~0.03}은 0.01·0.02·0.03.
 */
public record BuffRange(BigDecimal min, BigDecimal max) {
    public BuffRange {
        int scale = Math.max(0, Math.max(min.scale(), max.scale()));
        min = min.setScale(scale);
        max = max.setScale(scale);
        if (min.compareTo(max) > 0) {
            throw new IllegalArgumentException("범위의 앞이 뒤보다 큽니다: " + min + "~" + max);
        }
    }

    public static BuffRange parse(String text) {
        var parts = text.split("~", -1);
        if (parts.length > 2) {
            throw new IllegalArgumentException("숫자나 '최소~최대'여야 합니다: " + text);
        }
        try {
            var min = new BigDecimal(parts[0].strip());
            return new BuffRange(min, parts.length == 1 ? min : new BigDecimal(parts[1].strip()));
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("숫자나 '최소~최대'여야 합니다: " + text);
        }
    }

    public boolean fixed() {
        return min.equals(max);
    }

    public double roll(RandomGenerator random) {
        int steps = max.subtract(min).unscaledValue().intValueExact();
        return min.add(BigDecimal.valueOf(random.nextInt(steps + 1), min.scale())).doubleValue();
    }
}
