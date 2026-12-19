package kr.shkworld.shktown.core.audit;

/**
 * 관리 행위 사유 규칙 (POL-101). 단순 조회를 뺀 관리 행위는 사유가 있어야 실행된다.
 *
 * <p>사유는 명령의 마지막 인자들을 이어 붙인 값이다({@code <사유...>}). 앞뒤 공백을 없애고 연속 공백을 하나로 줄인다.
 */
public final class AdminReason {
    /** DB 열 길이와 같다 (admin_actions.reason). */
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

    /** 정규화된 사유의 문제. null·공백은 MISSING. */
    public static Problem problem(String reason) {
        var normalized = normalize(reason);
        if (normalized.isEmpty()) {
            return Problem.MISSING;
        }
        return normalized.codePointCount(0, normalized.length()) > MAX_LENGTH ? Problem.TOO_LONG : Problem.NONE;
    }
}
