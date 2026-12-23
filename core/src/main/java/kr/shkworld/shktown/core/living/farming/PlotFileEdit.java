package kr.shkworld.shktown.core.living.farming;

import kr.shkworld.shktown.core.living.farming.FarmingRules.Plot;
import kr.shkworld.shktown.core.mapsetup.MapSnippets;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** farming.yml의 {@code plots:} 목록 끝에 밭을 더한다. 다른 줄(값·주석·줄바꿈)은 그대로 둔다. */
public final class PlotFileEdit {
    private static final Pattern KEY = Pattern.compile("plots:\\s*(\\[\\s*])?\\s*(#.*)?");

    private PlotFileEdit() {}

    /** @throws IllegalArgumentException plots 줄이 없거나 한 줄 목록([{...}])이라 안전하게 더할 수 없을 때 */
    public static String append(String text, List<Plot> plots) {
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
        for (int i = key + 1; i < lines.size(); i++) {
            var line = lines.get(i);
            var body = line.strip();
            if (body.isEmpty() || body.startsWith("#")) {
                continue;
            }
            if (body.startsWith("- ")) {
                indent = line.substring(0, line.indexOf('-'));
            } else if (!Character.isWhitespace(line.charAt(0))) {
                break;
            }
            last = i;
        }
        if (match.group(1) != null) {
            lines.set(key, "plots:" + (match.group(2) == null ? "" : " " + match.group(2)));
        }
        var added = new ArrayList<String>();
        for (var plot : plots) {
            added.add(indent + MapSnippets.plot(plot.id(), new MapSnippets.Block(plot.x(), plot.y(), plot.z())));
        }
        lines.addAll(last + 1, added);
        return String.join(newline, lines);
    }
}
