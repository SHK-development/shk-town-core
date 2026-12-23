package kr.shkworld.shktown.service.phone;

import java.util.ArrayList;
import java.util.List;

/** 폰 화면 글 줄 나누기 (한 줄 한글 {@value #LINE_WIDTH}자, ASCII는 반 칸). 안내 창·문자·공지가 같이 쓴다. */
public final class PhoneText {
    static final double LINE_WIDTH = 14;

    private PhoneText() {}

    /** 한글 등은 1칸, ASCII는 0.5칸. */
    static double width(int codePoint) {
        return codePoint < 0x80 ? 0.5 : 1;
    }

    /**
     * 줄바꿈과 띄어쓰기 단위로 {@value #LINE_WIDTH}칸씩 나눈다. 한 줄보다 긴 낱말은 글자 단위로 자른다.
     * {@code maxLines}줄을 넘으면 마지막 줄 끝을 "…"로 줄인다.
     */
    public static List<String> wrap(String text, int maxLines) {
        return wrap(text, maxLines, LINE_WIDTH);
    }

    /** {@link #wrap(String, int)}와 같고 한 줄이 {@code lineWidth}칸이다. */
    static List<String> wrap(String text, int maxLines, double lineWidth) {
        var lines = new ArrayList<String>();
        for (var paragraph : text.strip().split("\\R")) {
            wrapParagraph(paragraph.strip(), lines, lineWidth);
        }
        if (lines.size() <= maxLines) {
            return List.copyOf(lines);
        }
        var kept = new ArrayList<>(lines.subList(0, maxLines - 1));
        kept.add(shorten(lines.get(maxLines - 1), lineWidth));
        return List.copyOf(kept);
    }

    /** {@code n}번째 줄(1부터). 없으면 빈 값. */
    public static String line(String text, int maxLines, int n) {
        var lines = wrap(text, maxLines);
        return n >= 1 && n <= lines.size() ? lines.get(n - 1) : "";
    }

    private static void wrapParagraph(String text, List<String> lines, double lineWidth) {
        if (text.isEmpty()) {
            lines.add("");
            return;
        }
        var line = new StringBuilder();
        double used = 0;
        for (var word : text.split(" +")) {
            double wordWidth = word.codePoints().mapToDouble(PhoneText::width).sum();
            double needed = line.isEmpty() ? wordWidth : used + width(' ') + wordWidth;
            if (needed <= lineWidth) {
                if (!line.isEmpty()) {
                    line.append(' ');
                }
                line.append(word);
                used = needed;
                continue;
            }
            if (!line.isEmpty()) {
                lines.add(line.toString());
                line.setLength(0);
                used = 0;
            }
            for (var it = word.codePoints().iterator(); it.hasNext(); ) {
                int cp = it.next();
                if (used + width(cp) > lineWidth) {
                    lines.add(line.toString());
                    line.setLength(0);
                    used = 0;
                }
                line.appendCodePoint(cp);
                used += width(cp);
            }
        }
        lines.add(line.toString());
    }

    private static String shorten(String line, double lineWidth) {
        var result = new StringBuilder();
        double used = 0;
        for (var it = line.codePoints().iterator(); it.hasNext(); ) {
            int cp = it.next();
            if (used + width(cp) > lineWidth - 1) {
                break;
            }
            result.appendCodePoint(cp);
            used += width(cp);
        }
        return result.toString().stripTrailing() + "…";
    }
}
