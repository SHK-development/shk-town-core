package kr.shkworld.shktown.config.workbench;

import kr.shkworld.shktown.config.ConfigInts;
import org.bukkit.configuration.ConfigurationSection;

import java.util.function.Consumer;

/**
 * workbench.yml {@code click-board}: 도마·믹싱볼(클릭 조리, COOK-REQ-010)의 우클릭 투입 설정. 섹션이 없거나 값이 범위를
 * 벗어나면 기본값을 쓰고 경고한다 (기능을 끄지 않는다).
 *
 * @param inputSlots    투입 칸 수 (9의 배수). 칸마다 한 묶음까지 들어간다
 * @param insertPerClick 우클릭 한 번에 올리는 최대 개수 (0이면 손에 든 전부)
 * @param guideDistance 이 거리(블록) 안에 처음 다가오면 사용법을 알려 준다
 * @param displayHeight 조리대 블록 중심에서 안내 글자(TextDisplay)까지의 높이 (블록)
 * @param itemHeight    조리대 블록 중심에서 올린 재료 실물까지의 높이 (블록)
 */
public record ClickBoardSettings(int inputSlots, int insertPerClick, double guideDistance, double displayHeight,
                                 double itemHeight) {
    public static final ClickBoardSettings DEFAULT = new ClickBoardSettings(9, 0, 3.0, 1.2, 0.52);

    public ClickBoardSettings {
        if (inputSlots < 9 || inputSlots > 54 || inputSlots % 9 != 0) {
            throw new IllegalArgumentException("input-slots는 9~54 사이 9의 배수여야 합니다: " + inputSlots);
        }
        if (insertPerClick < 0) {
            throw new IllegalArgumentException("insert-per-click은 0 이상이어야 합니다: " + insertPerClick);
        }
        if (!(guideDistance > 0)) {
            throw new IllegalArgumentException("guide-distance는 0보다 커야 합니다: " + guideDistance);
        }
    }

    public static ClickBoardSettings load(ConfigurationSection section, Consumer<String> warn) {
        if (section == null) {
            return DEFAULT;
        }
        int slots = ConfigInts.within(section, "input-slots", DEFAULT.inputSlots, 9, 54, warn);
        if (slots % 9 != 0) {
            warn.accept("click-board.input-slots = " + slots + " 는 9의 배수여야 합니다. 기본값 " + DEFAULT.inputSlots + "을(를) 씁니다.");
            slots = DEFAULT.inputSlots;
        }
        int perClick = ConfigInts.within(section, "insert-per-click", DEFAULT.insertPerClick, 0, 64, warn);
        double guide = section.getDouble("guide-distance", DEFAULT.guideDistance);
        if (!(guide > 0) || guide > 32) {
            warn.accept("click-board.guide-distance = " + guide + " 는 0 초과 32 이하여야 합니다. 기본값 " + DEFAULT.guideDistance + "을(를) 씁니다.");
            guide = DEFAULT.guideDistance;
        }
        return new ClickBoardSettings(slots, perClick, guide, height(section, "display-height", DEFAULT.displayHeight, warn),
                height(section, "item-height", DEFAULT.itemHeight, warn));
    }

    private static double height(ConfigurationSection section, String key, double fallback, Consumer<String> warn) {
        double height = section.getDouble(key, fallback);
        if (height < -2 || height > 4) {
            warn.accept("click-board." + key + " = " + height + " 는 -2~4여야 합니다. 기본값 " + fallback + "을(를) 씁니다.");
            return fallback;
        }
        return height;
    }
}
