package kr.shkworld.shktown.integration.craftengine;

import java.util.logging.Level;

import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 서버를 켠 뒤 CraftEngine 리소스팩을 한 번 만든다. CraftEngine은 켤 때 팩을 다시 만들지 않아서, 이것이 없으면 플러그인이나
 * 글꼴·그림을 바꾸고 재시작해도 접속자는 이전 팩을 받는다.
 *
 * <p>{@code ce reload pack}은 CraftEngine 설정의 reload_pack 워크플로만 비동기로 실행한다. 아이템·블록 설정은 다시 읽지 않는다.
 * 실패해도 서버 기동과 다른 기능에는 영향이 없다.
 */
public final class StartupPackBuild implements Listener {
    static final String COMMAND = "ce reload pack";
    /** Glyphwork·ModelEngine·BetterHud가 자기 팩을 다 쓴 뒤에 합치도록 기동 완료 뒤 기다리는 시간. */
    private static final long DELAY_TICKS = 100;

    private final JavaPlugin plugin;

    private StartupPackBuild(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    /** config.yml resource-pack.generate-on-start. 키가 없는 기존 설정에서도 켠다. */
    public static void register(JavaPlugin plugin) {
        if (plugin.getConfig().getBoolean("resource-pack.generate-on-start", true)) {
            plugin.getServer().getPluginManager().registerEvents(new StartupPackBuild(plugin), plugin);
        }
    }

    @EventHandler
    public void onServerLoad(ServerLoadEvent event) {
        if (event.getType() == ServerLoadEvent.LoadType.STARTUP) {
            plugin.getServer().getScheduler().runTaskLater(plugin, this::build, DELAY_TICKS);
        }
    }

    private void build() {
        var server = plugin.getServer();
        if (!server.getPluginManager().isPluginEnabled("CraftEngine")) {
            return;
        }
        try {
            if (server.dispatchCommand(server.getConsoleSender(), COMMAND)) {
                plugin.getLogger().info("리소스팩 생성을 요청했습니다 (" + COMMAND + "). 결과는 CraftEngine 로그에 나옵니다.");
            } else {
                plugin.getLogger().warning("리소스팩 생성 명령을 찾지 못했습니다: " + COMMAND);
            }
        } catch (RuntimeException | LinkageError e) {
            plugin.getLogger().log(Level.WARNING, "리소스팩 생성을 요청하지 못했습니다. 콘솔에서 직접 실행해 주세요: " + COMMAND, e);
        }
    }
}
