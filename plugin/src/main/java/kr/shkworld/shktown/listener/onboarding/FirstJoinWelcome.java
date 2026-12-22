package kr.shkworld.shktown.listener.onboarding;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 처음 접속한 플레이어에게 환영 화면(Glyphwork {@code shk-welcome})을 연다. [임시] 신규 플레이어가 안내 NPC를 직접 찾아야 하는
 * 끊김을 메우는 스위치다. 안내 방식(CITYHALL-REQ-002)은 개발자 결정 대기이므로 기본은 꺼짐이고, 개발 서버 설정에서만 켠다.
 * 메뉴는 {@code /shkui open}을 거쳐 글꼴에 맞는 이름으로 열린다.
 */
public final class FirstJoinWelcome implements Listener {
    private static final Pattern MENU = Pattern.compile("[A-Za-z0-9_-]+");
    static final long DEFAULT_DELAY_TICKS = 40;
    static final long MAX_DELAY_TICKS = 200;

    /** {@code ui.welcome-menu}(비우면 꺼짐)와 접속 뒤 기다릴 틱 {@code ui.welcome-delay-ticks}. */
    public record Settings(String menu, long delayTicks) {
        /** 꺼져 있거나 메뉴 이름이 잘못되면 비어 있다. 잘못된 지연은 기본값으로 바꾸고 {@code warnings}에 남긴다. */
        public static Optional<Settings> parse(ConfigurationSection ui, java.util.function.Consumer<String> warnings) {
            if (ui == null) {
                return Optional.empty();
            }
            var menu = ui.getString("welcome-menu", "").trim();
            if (menu.isEmpty()) {
                return Optional.empty();
            }
            if (!MENU.matcher(menu).matches()) {
                warnings.accept("ui.welcome-menu '" + menu + "'은 메뉴 이름이 아닙니다 (영문·숫자·_·-). 첫 접속 환영 화면을 끕니다.");
                return Optional.empty();
            }
            var delay = ui.getLong("welcome-delay-ticks", DEFAULT_DELAY_TICKS);
            if (delay < 0 || delay > MAX_DELAY_TICKS) {
                warnings.accept("ui.welcome-delay-ticks " + delay + "은 0~" + MAX_DELAY_TICKS + " 밖입니다. 기본값 "
                        + DEFAULT_DELAY_TICKS + "을 씁니다.");
                delay = DEFAULT_DELAY_TICKS;
            }
            return Optional.of(new Settings(menu, delay));
        }

        String command(String player) {
            return "shkui open " + menu + " " + player;
        }
    }

    private final Plugin plugin;
    /** 비어 있으면 꺼짐. */
    private Optional<Settings> settings;

    public FirstJoinWelcome(Plugin plugin, Optional<Settings> settings) {
        this.plugin = plugin;
        this.settings = settings;
    }

    /** 다시 읽기(/shktown reload config). */
    public void reload(Optional<Settings> settings) {
        this.settings = settings;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        var player = event.getPlayer();
        if (player.hasPlayedBefore() || settings.isEmpty()) {
            return;
        }
        var settings = this.settings.get();
        // 접속 직후에는 클라이언트가 화면을 받지 못할 수 있어 잠시 뒤에 연다. 그 사이 나가면 열지 않는다.
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            if (player.isOnline()) {
                plugin.getServer().dispatchCommand(plugin.getServer().getConsoleSender(), settings.command(player.getName()));
            }
        }, settings.delayTicks());
    }
}
