package kr.shkworld.shktown.message;

import kr.shkworld.shktown.core.common.TextWidth;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.util.ArrayList;
import java.util.List;

/** 아이템 설명의 "├ 이름 | 값" 표 (specs/ui/workbench-ui.md 툴팁 형식). |와 값이 각각 같은 세로 위치에 온다. */
public final class LoreTable {
    private static final int GAP = 4;

    private LoreTable() {}

    /** 이름과 값으로 나뉜 한 줄. */
    public record Line(Component label, Component value) {}

    public static List<Component> of(List<Line> lines) {
        var labels = new ArrayList<Component>();
        for (int i = 0; i < lines.size(); i++) {
            labels.add(Component.text(i == lines.size() - 1 ? "└ " : "├ ", NamedTextColor.GRAY).append(lines.get(i).label()));
        }
        int column = TextWidth.column(labels.stream().map(LoreTable::width).toList(), GAP);
        var result = new ArrayList<Component>();
        for (int i = 0; i < lines.size(); i++) {
            var gap = TextWidth.gap(column - width(labels.get(i)));
            result.add(Component.empty().decoration(TextDecoration.ITALIC, false).append(labels.get(i))
                    .append(Component.text(" ".repeat(gap.plain())))
                    .append(Component.text(" ".repeat(gap.bold())).decorate(TextDecoration.BOLD))
                    .append(Component.text("| ", NamedTextColor.GRAY)).append(lines.get(i).value()));
        }
        return result;
    }

    private static int width(Component text) {
        return TextWidth.of(PlainTextComponentSerializer.plainText().serialize(text));
    }
}
