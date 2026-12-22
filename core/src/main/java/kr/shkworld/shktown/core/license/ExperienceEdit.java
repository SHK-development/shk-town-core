package kr.shkworld.shktown.core.license;

import java.util.Optional;

/**
 * 운영진이 입력한 경험치 조정값. 부호가 없으면 그 값으로 정하고({@code 500}), 있으면 지금 값에 더하거나 뺀다({@code +500},
 * {@code -500}). 결과는 0과 그 등급의 상한(다음 승급에 필요한 경험치) 사이로 맞춘다. 등급은 바꾸지 않는다.
 */
public record ExperienceEdit(boolean relative, int amount) {
    private static final int MAX_DIGITS = 9;

    /** 숫자가 아니거나 9자리를 넘거나, 더하고 빼는 값이 0이면 빈 값. */
    public static Optional<ExperienceEdit> parse(String text) {
        if (text == null || text.isEmpty()) {
            return Optional.empty();
        }
        boolean relative = text.charAt(0) == '+' || text.charAt(0) == '-';
        var digits = relative ? text.substring(1) : text;
        if (digits.isEmpty() || digits.length() > MAX_DIGITS || !digits.chars().allMatch(c -> c >= '0' && c <= '9')) {
            return Optional.empty();
        }
        int amount = Integer.parseInt(digits);
        if (relative && amount == 0) {
            return Optional.empty();
        }
        return Optional.of(new ExperienceEdit(relative, text.charAt(0) == '-' ? -amount : amount));
    }

    /** 조정한 뒤의 경험치. {@code limit}이 음수면 상한이 없다. */
    public int apply(int current, int limit) {
        long wanted = relative ? (long) current + amount : amount;
        return (int) Math.max(0, Math.min(wanted, limit < 0 ? Integer.MAX_VALUE : limit));
    }

    /** 조정 결과: 바꾸기 전과 뒤의 경험치, 그 등급의 상한(없으면 음수). */
    public record Change(String grade, int before, int after, int limit) {
        /** 운영진에게 보일 "5급 경험치 120 → 500 (상한 2500)". */
        public String text() {
            return grade + " 경험치 " + before + " → " + after + (limit < 0 ? "" : " (상한 " + limit + ")");
        }
    }
}
