package kr.shkworld.shktown.config.workbench;

import kr.shkworld.shktown.config.ConfigInts;
import org.bukkit.configuration.ConfigurationSection;

/**
 * 작업대 Glyphwork 화면 설정 ({@code workbench.yml}의 {@code glyphwork}). 화면을 쓰는 작업대는 {@code stations.<ID>.screen}이 정한다.
 *
 * @param menu          메뉴의 기본 이름. 글꼴에 따라 뒤에 {@code -이름}이 더 붙는다
 * @param redrawTicks   진행 중에 화면을 다시 그리는 가장 짧은 간격. 막대가 움직이지 않으면 더 오래 그리지 않는다
 * @param openWaitTicks 열라고 한 뒤 이 시간 안에 화면이 나타나지 않으면 작업대를 닫는다
 */
public record SceneSettings(String menu, int redrawTicks, int openWaitTicks) {
    public static final SceneSettings DEFAULT = new SceneSettings("shk-workbench", 2, 40);

    public SceneSettings {
        if (menu.isBlank() || menu.contains(" ")) {
            throw new IllegalArgumentException("glyphwork.menu는 빈칸 없는 메뉴 이름이어야 합니다.");
        }
        if (redrawTicks < 1 || redrawTicks > 100) {
            throw new IllegalArgumentException("glyphwork.redraw-ticks는 1~100이어야 합니다.");
        }
        if (openWaitTicks < 1 || openWaitTicks > 200) {
            throw new IllegalArgumentException("glyphwork.open-wait-ticks는 1~200이어야 합니다.");
        }
    }

    public static SceneSettings load(ConfigurationSection yaml) {
        var s = yaml.getConfigurationSection("glyphwork");
        return s == null ? DEFAULT : new SceneSettings(s.getString("menu", DEFAULT.menu()),
                ConfigInts.optional(s, "redraw-ticks", DEFAULT.redrawTicks()),
                ConfigInts.optional(s, "open-wait-ticks", DEFAULT.openWaitTicks()));
    }
}
