package kr.shkworld.shktown.core.common;

import java.util.Collection;

/**
 * 마인크래프트 기본 글꼴로 그린 한 줄의 폭(px, 굵지 않은 글자). 아이템 설명에서 여러 줄의 값을 같은 세로 위치에 맞출 때 쓴다.
 * 한글은 모두 8px이고 영문·숫자·기호는 글자마다 다르다.
 */
public final class TextWidth {
    private static final int SPACE = 4;
    private static final int BOLD_SPACE = 5;
    private static final int HANGUL = 8;
    private static final int LATIN = 6;

    private TextWidth() {
    }

    public static int of(String text) {
        return text.chars().map(TextWidth::of).sum();
    }

    /** 보통 빈칸(4px)과 굵은 빈칸(5px)의 수. */
    public record Gap(int plain, int bold) {}

    /** 빈칸만으로 {@code width}px를 채운다. 12px부터는 모두 되고, 그보다 좁으면 0·4·5·8·9·10px만 된다. */
    public static Gap gap(int width) {
        if (!fits(width)) {
            throw new IllegalArgumentException("빈칸으로 채울 수 없는 폭입니다: " + width);
        }
        int bold = width % SPACE;
        return new Gap((width - BOLD_SPACE * bold) / SPACE, bold);
    }

    /** 폭이 {@code widths}인 글자들 뒤로 {@code space}px 이상 띄운 곳 가운데, 모두 빈칸으로 맞출 수 있는 가장 가까운 위치. */
    public static int column(Collection<Integer> widths, int space) {
        int column = widths.stream().mapToInt(Integer::intValue).max().orElse(0) + space;
        while (!fits(widths, column)) {
            column++;
        }
        return column;
    }

    private static boolean fits(Collection<Integer> widths, int column) {
        return widths.stream().allMatch(width -> fits(column - width));
    }

    private static boolean fits(int width) {
        return width >= 0 && width >= BOLD_SPACE * (width % SPACE);
    }

    private static int of(int c) {
        return switch (c) {
            case '!', '\'', ',', '.', ':', ';', 'i', '|' -> 2;
            case '`', 'l' -> 3;
            case ' ', '"', '(', ')', '*', 'I', '[', ']', 't', '{', '}' -> 4;
            case '<', '>', 'f', 'k' -> 5;
            case '@', '~' -> 7;
            case '├', '└' -> 9;
            default -> c >= 0x1100 ? HANGUL : LATIN;
        };
    }
}
