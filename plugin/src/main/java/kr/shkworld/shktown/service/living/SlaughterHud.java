package kr.shkworld.shktown.service.living;

import kr.shkworld.shktown.core.common.Preference;
import kr.shkworld.shktown.core.common.Preferences;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * 도축 HUD: BetterHud 전용 팝업(UI-23, 서버 tools/ui/gen_slaughter_hud.py)과 그 값 (`%shktown_slaughter_*%`).
 * 메인 스레드가 세션 상태가 바뀔 때마다 불변 Map으로 바꿔 넣고, BetterHud·PlaceholderAPI 스레드는 읽기만 한다.
 * 체력은 공통 가상 체력(`%shktown_health_*%`)이 맡는다 (SLAUGHTER-DEC-013).
 */
final class SlaughterHud {
    static final String POPUP = "shk_slaughter";

    private final JavaPlugin plugin;
    private Preferences preferences = Preferences.DEFAULTS;
    /** 플레이어 → HUD 값. 세션이 없으면 비어 있다(값 없음 = 빈 문자열). */
    private final Map<UUID, Map<String, String>> values = new ConcurrentHashMap<>();
    /** 팝업을 띄운 플레이어 (메인 스레드). 이들은 액션바에 진행 상태를 중복 표시하지 않는다. */
    private final Set<UUID> shown = new HashSet<>();

    SlaughterHud(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    void preferences(Preferences preferences) {
        this.preferences = preferences;
    }

    /** HUD 값 하나. 세션이 없거나 모르는 키면 빈 문자열. 어느 스레드에서 불러도 된다. */
    String value(UUID player, String key) {
        return values.getOrDefault(player, Map.of()).getOrDefault(key, "");
    }

    /** 세션 상태를 내보낸다 (메인 스레드). 숫자는 구분 기호 없는 정수 문자열이다 (UI-07 형식 규칙). */
    void publish(UUID id, String title, int killed, int expected, long secondsLeft, int secondsTotal) {
        values.put(id, Map.of(
                "slaughter_title", title,
                "slaughter_count", killed + "/" + expected,
                "slaughter_killed", String.valueOf(killed),
                "slaughter_total", String.valueOf(expected),
                "slaughter_time", SlaughterModule.clock(secondsLeft),
                "slaughter_time_left", String.valueOf(secondsLeft),
                "slaughter_time_total", String.valueOf(secondsTotal)));
    }

    boolean shown(UUID id) {
        return shown.contains(id);
    }

    /** BetterHud가 있고 HUD 설정이 켜져 있으면 도축 팝업을 띄운다. */
    void show(Player player) {
        var server = plugin.getServer();
        if (!server.getPluginManager().isPluginEnabled("BetterHud")
                || !preferences.enabled(player.getUniqueId(), Preference.HUD)) {
            return;
        }
        try {
            if (server.dispatchCommand(server.getConsoleSender(), "hud popup show " + player.getName() + " " + POPUP)) {
                shown.add(player.getUniqueId());
            }
        } catch (RuntimeException error) {
            plugin.getLogger().log(Level.WARNING, "도축 HUD 팝업을 띄우지 못했습니다 (액션바로 표시): " + player.getName(), error);
        }
    }

    void hide(UUID id) {
        if (!shown.remove(id)) {
            return;
        }
        var server = plugin.getServer();
        var player = server.getPlayer(id);
        if (player != null && server.getPluginManager().isPluginEnabled("BetterHud")) {
            try {
                server.dispatchCommand(server.getConsoleSender(), "hud popup hide " + player.getName() + " " + POPUP);
            } catch (RuntimeException error) {
                plugin.getLogger().log(Level.WARNING, "도축 HUD 팝업을 닫지 못했습니다: " + player.getName(), error);
            }
        }
    }

    /** 세션이 끝나면 값과 팝업을 모두 걷는다. */
    void clear(UUID id) {
        values.remove(id);
        hide(id);
    }
}
