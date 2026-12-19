package kr.shkworld.shktown.service.alpha;

import kr.shkworld.shktown.core.alpha.ConfigVersion;
import kr.shkworld.shktown.core.alpha.PlayEventQueue;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.alpha.ConfigSnapshotStorage;
import kr.shkworld.shktown.persistence.alpha.PlayEventStorage;
import kr.shkworld.shktown.persistence.alpha.PlaySessionStorage;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.time.Duration;

/**
 * 알파 플레이 데이터 수집 (alpha-data.md)의 조립: 쓰기 스레드, 접속 세션, 플레이 이벤트 기록기와 그 주기 작업.
 * 스키마·설정 읽기·실패 처리는 {@code AlphaDataBootstrap}이 맡는다.
 */
public final class AlphaData {
    private static final long TICKS_PER_SECOND = 20;

    private final JavaPlugin plugin;
    private final AlphaDataWriter writer;
    private final PlaySessions sessions;
    private final PlayEventRecorder recorder;
    private final ConfigSnapshotStorage snapshotStorage;
    private final long heartbeatTicks;
    private final long flushTicks;
    private final Duration closeTimeout;

    /**
     * @param heartbeatMinutes     세션 생존 시각을 갱신하는 주기
     * @param flushSeconds         쌓인 이벤트를 DB에 쓰는 주기
     * @param shutdownFlushSeconds 종료 때 남은 기록을 기다리는 최대 시간
     */
    public AlphaData(JavaPlugin plugin, DataSource database, PlaySessionStorage sessionStorage,
                     PlayEventStorage eventStorage, ConfigSnapshotStorage snapshotStorage, int heartbeatMinutes,
                     int flushSeconds, int shutdownFlushSeconds) {
        this.plugin = plugin;
        this.snapshotStorage = snapshotStorage;
        this.writer = new AlphaDataWriter(database, plugin.getLogger());
        this.sessions = new PlaySessions(plugin, writer, sessionStorage, System::currentTimeMillis);
        this.recorder = new PlayEventRecorder(writer, eventStorage, new PlayEventQueue(PlayEventQueue.DEFAULT_CAPACITY),
                System::currentTimeMillis, plugin.getLogger());
        this.heartbeatTicks = heartbeatMinutes * 60 * TICKS_PER_SECOND;
        this.flushTicks = flushSeconds * TICKS_PER_SECOND;
        this.closeTimeout = Duration.ofSeconds(shutdownFlushSeconds);
    }

    /** 이벤트 수신과 주기 작업(메인 스레드에서 값을 모아 쓰기 스레드에 넘긴다)을 시작한다. */
    public void enable() {
        sessions.enable();
        var scheduler = plugin.getServer().getScheduler();
        scheduler.runTaskTimer(plugin, sessions::heartbeat, heartbeatTicks, heartbeatTicks);
        scheduler.runTaskTimer(plugin, recorder::flush, flushTicks, flushTicks);
    }

    public PlayEvents events() {
        return recorder;
    }

    /** 설정 스냅샷 기록 창구. 시각은 부른 시점이다 (쓰기가 늦어져도 설정이 바뀐 시각을 남긴다). */
    public ConfigSnapshots snapshots() {
        return (cause, version) -> record(cause, version);
    }

    private void record(String cause, ConfigVersion version) {
        long takenAt = System.currentTimeMillis();
        writer.write("설정 스냅샷", connection -> JdbcTransaction.run(connection, c -> {
            snapshotStorage.insert(c, takenAt, cause, version);
            return null;
        }));
    }

    /** 열린 세션을 shutdown으로 닫고 남은 이벤트를 쓴 뒤, 제한 시간까지만 기다린다. DB 연결을 닫기 전에 부른다. */
    public void close() {
        sessions.closeAll();
        recorder.flush();
        writer.close(closeTimeout);
    }
}
