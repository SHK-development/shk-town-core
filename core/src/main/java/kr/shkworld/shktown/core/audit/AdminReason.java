package kr.shkworld.shktown.core.audit;

/**
 * 관리 행위 사유 규칙 (POL-101). 단순 조회를 뺀 관리 행위는 사유가 있어야 실행된다.
 *
 * <p>사유는 명령의 마지막 인자들을 이어 붙인 값이다({@code <사유...>}). 앞뒤 공백을 없애고 연속 공백을 하나로 줄인다.
 */
public final class AdminReason {
    /**
     * DB 열 길이와 같다 (admin_actions.reason). UTF-16 단위로 센다: 이모지는 2자로 세어 MySQL(utf8mb4, 코드 포인트)과
     * H2(UTF-16) 어느 쪽 열 길이도 넘지 않는다.
     */
    public static final int MAX_LENGTH = 200;

    public enum Problem { NONE, MISSING, TOO_LONG }

    private AdminReason() {}

    public static String normalize(String raw) {
        return raw == null ? "" : raw.strip().replaceAll("\\s+", " ");
    }

    /** {@code args[from]}부터 끝까지를 사유로 읽는다. 인자가 모자라면 빈 문자열. */
    public static String join(String[] args, int from) {
        if (from >= args.length) {
            return "";
        }
        return normalize(String.join(" ", java.util.Arrays.copyOfRange(args, from, args.length)));
    }

    /**
     * 사유 바로 앞의 선택 숫자 인자({@code 7일}, {@code 3회}). 단위를 붙인 값만 그 인자로 읽어, 숫자로 시작하는
     * 사유({@code 2026 이벤트 보상})를 선택 인자로 먹지 않는다. 단위가 없거나 숫자가 아니면 빈 값: 거기서부터 사유다.
     *
     * @param units 받을 단위 (대소문자 무시, 예: {@code "일", "d"})
     */
    public static java.util.OptionalLong unitCount(String token, String... units) {
        if (token == null) {
            return java.util.OptionalLong.empty();
        }
        for (var unit : units) {
            int digits = token.length() - unit.length();
            if (digits < 1 || digits > 18 || !token.regionMatches(true, digits, unit, 0, unit.length())) {
                continue;
            }
            var number = token.substring(0, digits);
            if (number.chars().allMatch(c -> c >= '0' && c <= '9')) {
                return java.util.OptionalLong.of(Long.parseLong(number));
            }
        }
        return java.util.OptionalLong.empty();
    }

    /** 정규화된 사유의 문제. null·공백은 MISSING. */
    public static Problem problem(String reason) {
        var normalized = normalize(reason);
        if (normalized.isEmpty()) {
            return Problem.MISSING;
        }
        return normalized.length() > MAX_LENGTH ? Problem.TOO_LONG : Problem.NONE;
    }
}
