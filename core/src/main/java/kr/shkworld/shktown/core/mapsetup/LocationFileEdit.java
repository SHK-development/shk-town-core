package kr.shkworld.shktown.core.mapsetup;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * locations.yml 글에서 지점·구역 한 항목만 바꾼다. YAML 라이브러리로 다시 쓰면 운영자가 적어 둔 주석과 줄 모양이 사라지므로,
 * 해당 항목의 줄만 갈아 끼우고 나머지는 그대로 둔다. 결과가 맞는지는 호출자가 다시 읽어 확인한다.
 */
public final class LocationFileEdit {
    private static final Pattern LINE = Pattern.compile("\r\n|\n");

    private LocationFileEdit() {}

    /**
     * @param section points 또는 zones
     * @param entry   한 줄 값 ({@code {world: city, ...}})
     */
    public static String put(String text, String section, String id, String entry) {
        return edit(text, section, id, entry);
    }

    /** 항목을 지운다. 없으면 글을 그대로 돌려준다. */
    public static String remove(String text, String section, String id) {
        return edit(text, section, id, null);
    }

    private static String edit(String text, String section, String id, String entry) {
        var eol = text.contains("\r\n") ? "\r\n" : "\n";
        var lines = new ArrayList<>(List.of(LINE.split(text, -1)));
        int start = section(lines, section, entry != null);
        if (start < 0) {
            return text;
        }
        int childIndent = -1;
        int last = start;
        int from = -1;
        int to = -1;
        var key = Pattern.compile("(['\"]?)" + Pattern.quote(id) + "\\1\\s*:.*");
        for (int i = start + 1; i < lines.size(); i++) {
            var line = lines.get(i);
            if (!content(line)) {
                continue;
            }
            int indent = indent(line);
            if (indent == 0) {
                break;
            }
            childIndent = childIndent < 0 ? indent : childIndent;
            if (indent <= childIndent) {
                if (from < 0 && key.matcher(line.strip()).matches()) {
                    from = i;
                } else if (from >= 0 && to < 0) {
                    to = last + 1;
                }
            }
            last = i;
        }
        if (from >= 0) {
            to = to < 0 ? last + 1 : to;
            var comment = to == from + 1 ? trailingComment(lines.get(from)) : "";
            lines.subList(from, to).clear();
            if (entry != null) {
                lines.add(from, " ".repeat(childIndent) + id + ": " + entry + comment);
            }
        } else if (entry != null) {
            lines.add(last + 1, " ".repeat(childIndent < 0 ? 2 : childIndent) + id + ": " + entry);
        }
        return String.join(eol, lines);
    }

    /** 섹션 줄 번호. 빈 목록 {@code {}}은 항목을 넣을 수 있게 푼다. 없으면 만들거나(create) -1. */
    private static int section(List<String> lines, String section, boolean create) {
        var open = Pattern.compile(section + ":\\s*(#.*)?");
        var empty = Pattern.compile(section + ":\\s*\\{\\s*}\\s*(#.*)?");
        for (int i = 0; i < lines.size(); i++) {
            var line = lines.get(i);
            if (open.matcher(line).matches()) {
                return i;
            }
            var match = empty.matcher(line);
            if (match.matches()) {
                if (create) {
                    lines.set(i, section + ":" + (match.group(1) == null ? "" : "  " + match.group(1)));
                }
                return i;
            }
            if (line.startsWith(section + ":")) {
                throw new IllegalArgumentException(section + "가 한 줄로 적혀 있어 고칠 수 없습니다. 항목을 한 줄에 하나씩 적으세요.");
            }
        }
        if (!create) {
            return -1;
        }
        if (!lines.isEmpty() && lines.getLast().isEmpty()) {
            lines.removeLast();
        }
        lines.add(section + ":");
        lines.add("");
        return lines.size() - 2;
    }

    private static boolean content(String line) {
        var text = line.strip();
        return !text.isEmpty() && !text.startsWith("#");
    }

    private static int indent(String line) {
        int count = 0;
        while (count < line.length() && line.charAt(count) == ' ') {
            count++;
        }
        return count;
    }

    private static String trailingComment(String line) {
        int close = line.lastIndexOf('}');
        var rest = close < 0 ? "" : line.substring(close + 1);
        return rest.strip().startsWith("#") ? rest : "";
    }
}
