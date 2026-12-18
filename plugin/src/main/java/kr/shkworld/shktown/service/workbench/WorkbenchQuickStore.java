package kr.shkworld.shktown.service.workbench;

import kr.shkworld.shktown.core.common.QuickAccess;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.QuickAccessStorage;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 작업대 즐겨찾기·최근 사용의 메모리 사본과 DB 저장 ({@link WorkbenchEngine}에서 분리, T-CORE-020). 플레이어와 작업대 유형마다
 * 하나이며 설치 위치와는 무관하다.
 */
final class WorkbenchQuickStore {
    private final JavaPlugin plugin;
    private final DataSource database;
    private final QuickAccessStorage storage;
    private final WorkbenchTasks tasks;
    private final Map<String, QuickAccess> cache = new ConcurrentHashMap<>();
    private final Object write = new Object();

    WorkbenchQuickStore(JavaPlugin plugin, DataSource database, QuickAccessStorage storage, WorkbenchTasks tasks) {
        this.plugin = plugin;
        this.database = database;
        this.storage = storage;
        this.tasks = tasks;
    }

    /** 메모리 사본을 돌려주고, 없으면 DB에서 읽어 보관한다 (비동기 스레드). 읽기에 실패하면 빈 목록을 보관하지 않고 예외를 낸다. */
    QuickAccess load(Connection connection, UUID playerId, String stationId) throws SQLException {
        var key = key(playerId, stationId);
        var quick = cache.get(key);
        if (quick == null) {
            var loaded = storage.load(connection, playerId, scope(stationId));
            quick = Optional.ofNullable(cache.putIfAbsent(key, loaded)).orElse(loaded);
        }
        return quick;
    }

    /** 메모리에 먼저 반영하고 비동기로 저장한다. 저장은 한 번에 하나씩, 항상 최신 값을 써서 순서가 뒤바뀌지 않는다. */
    void save(WorkbenchSession session, QuickAccess access) {
        var id = session.playerId();
        var stationId = session.placed().station().id();
        var key = key(id, stationId);
        session.quick(access);
        cache.put(key, access);
        tasks.async(() -> {
            synchronized (write) {
                var latest = cache.get(key);
                return JdbcTransaction.run(database, c -> {
                    storage.save(c, id, scope(stationId), latest);
                    return null;
                });
            }
        }, ignored -> {}, () -> plugin.getLogger().warning("작업대 즐겨찾기·최근 사용 저장 실패: player=" + id
                + ", station=" + stationId));
    }

    private static String scope(String stationId) {
        return "workbench:" + stationId;
    }

    private static String key(UUID playerId, String stationId) {
        return playerId + "/" + stationId;
    }
}
