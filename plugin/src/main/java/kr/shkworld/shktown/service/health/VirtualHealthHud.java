package kr.shkworld.shktown.service.health;

import kr.shkworld.shktown.core.common.Preference;
import kr.shkworld.shktown.core.common.Preferences;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

/**
 * 공통 능력치 HUD (POLICIES-POL-058·089, BetterHud 상시 HUD: vitals.yml huds, 능력치를 끄면 {@link #FALLBACK_HUDS}).
 * 도축 HUD와 별개로 도축 중에도 함께 뜬다. HUD 설정({@code ui.hud})을 끈 플레이어와
 * 크리에이티브·관전 모드인 플레이어에게는 띄우지 않는다(개발자 2026-12-23: 지금 게임 모드를 구분할 수 있게).
 * BetterHud의 default-hud에는 넣지 않는다: 플레이어마다 {@code hud hud add/remove}로 켜고 끈다.
 */
public final class VirtualHealthHud implements Listener {
    /** 능력치(vitals.yml)를 켜지 못했을 때 띄우는 HUD. 배고픔·목마름 칸은 비어도 체력은 보인다. */
    public static final List<String> FALLBACK_HUDS = List.of("shk_vitals_hud");
    /** 접속 직후 개인 설정을 읽을 시간 (PlayerPreferences는 접속 뒤 비동기로 읽는다). */
    private static final long JOIN_DELAY_TICKS = 60L;

    private final JavaPlugin plugin;
    private final Preferences preferences;
    private final Set<UUID> shown = new HashSet<>();
    private List<String> huds;

    /** @param huds 띄울 HUD (능력치가 켜져 있으면 {@code VitalsService#huds()}, 아니면 {@link #FALLBACK_HUDS}) */
    public VirtualHealthHud(JavaPlugin plugin, Preferences preferences, List<String> huds) {
        this.plugin = plugin;
        this.preferences = preferences;
        this.huds = List.copyOf(huds);
    }

    public void enable() {
        var server = plugin.getServer();
        server.getPluginManager().registerEvents(this, plugin);
        server.getOnlinePlayers().forEach(this::sync);
    }

    /** vitals.yml을 다시 읽었다: 목록이 바뀌었으면 보고 있던 플레이어의 HUD를 새 목록으로 바꾼다. */
    public void huds(List<String> next) {
        if (huds.equals(next)) {
            return;
        }
        var viewers = plugin.getServer().getOnlinePlayers().stream()
                .filter(player -> shown.contains(player.getUniqueId())).toList();
        viewers.forEach(this::hide);
        huds = List.copyOf(next);
        viewers.forEach(this::show);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        var id = event.getPlayer().getUniqueId();
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            var player = plugin.getServer().getPlayer(id);
            if (player != null) {
                sync(player);
            }
        }, JOIN_DELAY_TICKS);
    }

    /** 모드가 실제로 바뀐 다음 틱에 맞춘다: 이벤트 때는 아직 이전 모드다. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGameModeChange(PlayerGameModeChangeEvent event) {
        var player = event.getPlayer();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (!player.isOnline()) {
                return;
            }
            if (visibleIn(player.getGameMode())) {
                show(player);
            } else {
                hide(player);
            }
        });
    }

    static boolean visibleIn(GameMode mode) {
        return mode != GameMode.CREATIVE && mode != GameMode.SPECTATOR;
    }

    private boolean wanted(Player player) {
        return visibleIn(player.getGameMode()) && preferences.enabled(player.getUniqueId(), Preference.HUD);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        var id = event.getPlayer().getUniqueId();
        // 체력은 지우지 않는다: 접속을 끊었다 들어와 회복하는 것을 막는다 [임시, VirtualHealth 참조]
        shown.remove(id);
    }

    /** 접속 직후: 설정대로 맞춘다. BetterHud가 지난 접속의 HUD 목록을 되살렸을 수 있어, 띄우지 않을 플레이어에게서도 한 번 뺀다. */
    private void sync(Player player) {
        if (wanted(player)) {
            show(player);
        } else if (available()) {
            each("remove", player);
        }
    }

    /** HUD 설정이 켜져 있고 서바이벌·모험 모드이며 BetterHud가 있으면 띄운다. 이미 떠 있으면 그대로 둔다. */
    public void show(Player player) {
        if (shown.contains(player.getUniqueId()) || !available() || !wanted(player)) {
            return;
        }
        if (each("add", player)) {
            shown.add(player.getUniqueId());
        }
    }

    public void hide(Player player) {
        if (shown.remove(player.getUniqueId()) && available()) {
            each("remove", player);
        }
    }

    /** HUD마다 따로 실행한다: 등록되지 않은 HUD가 있어도 나머지는 바뀐다. 하나라도 실행됐으면 true. */
    private boolean each(String action, Player player) {
        boolean any = false;
        for (var hud : huds) {
            any |= dispatch("hud hud " + action + " " + player.getName() + " " + hud);
        }
        return any;
    }

    private boolean available() {
        return plugin.getServer().getPluginManager().isPluginEnabled("BetterHud");
    }

    private boolean dispatch(String command) {
        var server = plugin.getServer();
        try {
            return server.dispatchCommand(server.getConsoleSender(), command);
        } catch (RuntimeException error) {
            plugin.getLogger().log(Level.WARNING, "공통 체력 HUD 명령 실패: " + command, error);
            return false;
        }
    }
}
