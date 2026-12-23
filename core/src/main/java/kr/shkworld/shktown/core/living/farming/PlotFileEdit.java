package kr.shkworld.shktown.core.living.farming;

import kr.shkworld.shktown.core.living.farming.FarmingRules.Plot;
import kr.shkworld.shktown.core.mapsetup.MapSnippets;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.regex.Pattern;

/** farming.yml의 {@code plots:} 목록에서 밭을 빼고 끝에 새 밭을 더한다. 다른 줄(값·주석·줄바꿈)은 그대로 둔다. */
public final class PlotFileEdit {
    private static final Pattern KEY = Pattern.compile("plots:\\s*(\\[\\s*])?\\s*(#.*)?");
    private static final Pattern ID = Pattern.compile("^\\s*(?:-\\s+)?(?:\\{.*?)?\\bid:\\s*[\"']?([^\\s,}\"'#]+)");

    private PlotFileEdit() {}

    /**
     * @param dropped 목록에서 뺄 밭의 ID
     * @throws IllegalArgumentException plots 줄이 없거나 한 줄 목록([{...}])이라 안전하게 고칠 수 없을 때
     */
    public static String change(String text, Collection<String> dropped, List<Plot> plots) {
        var newline = text.contains("\r\n") ? "\r\n" : "\n";
        var lines = new ArrayList<>(List.of(text.split("\r?\n", -1)));
        int key = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).startsWith("plots:")) {
                key = i;
            }
        }
        var match = key < 0 ? null : KEY.matcher(lines.get(key));
        if (match == null || !match.matches()) {
            throw new IllegalArgumentException("farming.yml의 plots를 한 줄에 하나씩 적는 목록으로 바꿔야 합니다");
        }
        int last = key;
        String indent = "  ";
        var items = new ArrayList<List<Integer>>(); // 밭마다 차지하는 줄 번호
        for (int i = key + 1; i < lines.size(); i++) {
            var line = lines.get(i);
            var body = line.strip();
            if (body.isEmpty() || body.startsWith("#")) {
                continue;
            }
            if (body.startsWith("- ")) {
                indent = line.substring(0, line.indexOf('-'));
                items.add(new ArrayList<>());
            } else if (!Character.isWhitespace(line.charAt(0))) {
                break;
            }
            last = i;
            if (!items.isEmpty()) {
                items.getLast().add(i);
            }
        }
        if (match.group(1) != null) {
            lines.set(key, "plots:" + (match.group(2) == null ? "" : " " + match.group(2)));
        }
        var added = new ArrayList<String>();
        for (var plot : plots) {
            added.add(indent + MapSnippets.plot(plot.id(), new MapSnippets.Block(plot.x(), plot.y(), plot.z())));
        }
        lines.addAll(last + 1, added);
        var gone = items.stream().filter(item -> dropped.contains(id(item, lines))).toList();
        if (!items.isEmpty() && gone.size() == items.size() && plots.isEmpty()) {
            lines.set(key, "plots: []" + (match.group(2) == null ? "" : " " + match.group(2)));
        }
        gone.reversed().forEach(item -> item.reversed().forEach(line -> lines.remove((int) line)));
        return String.join(newline, lines);
    }

    /** 밭 하나가 적힌 줄에서 읽은 ID. 없으면 빈 글자. */
    private static String id(List<Integer> item, List<String> lines) {
        for (int line : item) {
            var found = ID.matcher(lines.get(line));
            if (found.find()) {
                return found.group(1);
            }
        }
        return "";
    }
}
