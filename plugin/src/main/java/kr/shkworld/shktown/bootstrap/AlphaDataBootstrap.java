package kr.shkworld.shktown.bootstrap;

import kr.shkworld.shktown.config.ConfigInts;
import kr.shkworld.shktown.core.alpha.EndReason;
import kr.shkworld.shktown.listener.alpha.AfkListener;
import kr.shkworld.shktown.listener.alpha.CommandUseListener;
import kr.shkworld.shktown.listener.alpha.GuiOpenListener;
import kr.shkworld.shktown.listener.alpha.LicenseUseListener;
import kr.shkworld.shktown.listener.alpha.WorkUseListener;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.alpha.ConfigSnapshotStorage;
import kr.shkworld.shktown.persistence.alpha.PlayEventStorage;
import kr.shkworld.shktown.persistence.alpha.PlaySessionStorage;
import kr.shkworld.shktown.service.alpha.AlphaData;
import kr.shkworld.shktown.service.alpha.ConfigSnapshots;
import kr.shkworld.shktown.service.alpha.PlayEvents;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.SQLException;

/**
 * 알파 플레이 데이터 수집 (alpha-data.md). 접속 세션과 플레이 이벤트를 기존 DB에 비동기로 쓴다. 꺼져 있거나 준비에 실패하면
 * (경고 한 번) 아무것도 기록하지 않는다: 보조 기록이라 다른 기능을 막지 않는다.
 */
public final class AlphaDataBootstrap {
    static final int DEFAULT_HEARTBEAT_MINUTES = 5;
    static final int DEFAULT_FLUSH_SECONDS = 10;
    static final int DEFAULT_SHUTDOWN_FLUSH_SECONDS = 5;
    /** 입력이 이 시간 넘게 없으면 AFK 구간으로 센다 (공무직 AFK 기준과 같은 5분). */
    static final int DEFAULT_AFK_MINUTES = 5;

    private final AlphaData data;

    private AlphaDataBootstrap(AlphaData data) {
        this.data = data;
    }

    public static AlphaDataBootstrap start(JavaPlugin plugin, DataSource database) {
        var config = plugin.getConfig().getConfigurationSection("alpha-data");
        if (config != null && !config.getBoolean("enabled", true)) {
            return new AlphaDataBootstrap(null);
        }
        var logger = plugin.getLogger();
        try {
            var sessions = new PlaySessionStorage();
            sessions.initialize(database);
            var events = new PlayEventStorage();
            events.initialize(database);
            var snapshots = new ConfigSnapshotStorage();
            snapshots.initialize(database);
            // 이전 실행이 비정상 종료되어 열린 채 남은 세션을 먼저 닫는다 (새 접속 기록보다 앞서야 한다).
            int crashed = JdbcTransaction.run(database, c -> sessions.closeLeftovers(c, EndReason.CRASH));
            if (crashed > 0) {
                logger.info("[알파 데이터] 비정상 종료로 열려 있던 세션 " + crashed + "개를 crash로 닫았습니다.");
            }
            var data = new AlphaData(plugin, database, sessions, events, snapshots,
                    ConfigInts.within(config, "heartbeat-minutes", DEFAULT_HEARTBEAT_MINUTES, 1, 60, logger::warning),
                    ConfigInts.within(config, "flush-seconds", DEFAULT_FLUSH_SECONDS, 1, 300, logger::warning),
                    ConfigInts.within(config, "shutdown-flush-seconds", DEFAULT_SHUTDOWN_FLUSH_SECONDS, 1, 60,
                            logger::warning));
            data.enable();
            var pluginManager = plugin.getServer().getPluginManager();
            pluginManager.registerEvents(new GuiOpenListener(plugin, data.events()), plugin);
            pluginManager.registerEvents(new CommandUseListener(plugin, data.events()), plugin);
            int afkMinutes = ConfigInts.within(config, "afk-minutes", DEFAULT_AFK_MINUTES, 1, 120, logger::warning);
            var afk = new AfkListener(data.events(), afkMinutes * 60_000L, System::currentTimeMillis);
            plugin.getServer().getOnlinePlayers().forEach(afk::begin);
            pluginManager.registerEvents(afk, plugin);
            pluginManager.registerEvents(new WorkUseListener(data.events(), System::currentTimeMillis), plugin);
            pluginManager.registerEvents(new LicenseUseListener(plugin, data.events()), plugin);
            return new AlphaDataBootstrap(data);
        } catch (IOException | SQLException | RuntimeException error) {
            logger.warning("알파 데이터 수집을 켜지 못해 기록하지 않습니다 (DB 확인): " + error);
            return new AlphaDataBootstrap(null);
        }
    }

    /** 기록하는 쪽에 줄 창구. 꺼져 있으면 아무것도 하지 않는 창구. */
    public PlayEvents events() {
        return data == null ? PlayEvents.NONE : data.events();
    }

    /** 설정 스냅샷 기록 창구. 꺼져 있으면 아무것도 하지 않는 창구. */
    public ConfigSnapshots snapshots() {
        return data == null ? ConfigSnapshots.NONE : data.snapshots();
    }

    public void close() {
        if (data != null) {
            data.close();
        }
    }
}
