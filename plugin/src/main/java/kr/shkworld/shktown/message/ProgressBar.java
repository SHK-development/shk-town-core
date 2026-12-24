package kr.shkworld.shktown.message;

import kr.shkworld.shktown.core.common.ProgressCells;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;

/** 액션바 문구의 {@code <bar>} 자리에 끼우는 진행 막대. */
public final class ProgressBar {
    private static final int CELLS = 20;

    private ProgressBar() {}

    public static Component of(double ratio) {
        int filled = ProgressCells.filled(ratio, CELLS);
        return Component.text()
                .append(Component.text("|".repeat(filled), NamedTextColor.GREEN))
                .append(Component.text("|".repeat(CELLS - filled), NamedTextColor.DARK_GRAY))
                .decorate(TextDecoration.BOLD)
                .build();
    }
}
