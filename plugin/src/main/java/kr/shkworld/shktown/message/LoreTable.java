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

    /** "├ 이름 | 값" 줄들. */
    public static List<Component> of(List<Line> lines) {
        var bar = Component.text("| ", NamedTextColor.GRAY);
        var branched = tree(lines.stream().map(line -> new Line(line.label(), bar.append(line.value()))).toList());
        return aligned(branched, TextWidth.column(widths(branched), GAP));
    }

    /** 줄마다 앞에 가지 모양을 붙인다 (마지막 줄은 └). */
    public static List<Line> tree(List<Line> lines) {
        var branched = new ArrayList<Line>();
        for (int i = 0; i < lines.size(); i++) {
            var branch = Component.text(i == lines.size() - 1 ? "└ " : "├ ", NamedTextColor.GRAY);
            branched.add(new Line(branch.append(lines.get(i).label()), lines.get(i).value()));
        }
        return branched;
    }

    /** 줄마다 이름의 폭(픽셀). 여러 묶음을 같은 세로 위치에 맞출 때 {@link TextWidth#column}에 함께 넘긴다. */
    public static List<Integer> widths(List<Line> lines) {
        return lines.stream().map(line -> width(line.label())).toList();
    }

    /** 값이 모두 {@code column}px에서 시작하도록 이름 뒤를 빈칸으로 채운다 (보통 빈칸 4px, 굵은 빈칸 5px). */
    public static List<Component> aligned(List<Line> lines, int column) {
        var result = new ArrayList<Component>();
        for (var line : lines) {
            var gap = TextWidth.gap(column - width(line.label()));
            result.add(Component.empty().decoration(TextDecoration.ITALIC, false).append(line.label())
                    .append(Component.text(" ".repeat(gap.plain())))
                    .append(Component.text(" ".repeat(gap.bold())).decorate(TextDecoration.BOLD))
                    .append(line.value()));
        }
        return result;
    }

    private static int width(Component text) {
        return TextWidth.of(PlainTextComponentSerializer.plainText().serialize(text));
    }
}
