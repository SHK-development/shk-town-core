package kr.shkworld.shktown.core.alpha;

import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 알파 플레이 이벤트 한 건 (alpha-data.md ADATA-REQ-002). 개인정보 최소 원칙에 따라 플레이어는 UUID로만 남긴다.
 *
 * @param at     발생 시각(밀리초)
 * @param kind   짧은 영문 코드 (소문자·숫자·밑줄, 최대 {@link #MAX_KIND}자). 예: gui_open
 * @param detail 짧은 세부 (GUI ID·원인·명령 이름). 없으면 null. {@link #MAX_DETAIL}자로 잘린다
 * @param world  발생 월드 이름
 * @param x      발생 위치의 블록 좌표
 */
public record PlayEvent(long at, UUID player, String kind, String detail, String world, int x, int y, int z) {
    public static final int MAX_KIND = 24;
    public static final int MAX_DETAIL = 64;
    private static final Pattern KIND = Pattern.compile("[a-z0-9_]{1,%d}".formatted(MAX_KIND));

    public PlayEvent {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(world, "world");
        if (kind == null || !KIND.matcher(kind).matches()) {
            throw new IllegalArgumentException("종류는 소문자·숫자·밑줄 1~" + MAX_KIND + "자여야 합니다: " + kind);
        }
        detail = shorten(detail);
    }

    /** 공백뿐이면 null, 길면 {@link #MAX_DETAIL}자로 자른다 (서로게이트 쌍은 쪼개지 않는다). */
    static String shorten(String detail) {
        if (detail == null || detail.isBlank()) {
            return null;
        }
        var text = detail.strip();
        if (text.length() <= MAX_DETAIL) {
            return text;
        }
        int end = MAX_DETAIL;
        if (Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end);
    }
}
