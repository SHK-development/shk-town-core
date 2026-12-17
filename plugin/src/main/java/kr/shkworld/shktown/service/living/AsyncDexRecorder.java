package kr.shkworld.shktown.service.living;

import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.living.DexContent;
import kr.shkworld.shktown.persistence.living.LifeRecords;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * {@link DexRecorder}의 DB 구현. 시도·성공과 아이템 획득을 한 트랜잭션으로 비동기 스레드에서 쓴다.
 * {@link PlayerTasks#background}로 실행하므로 플레이어를 "작업 중"으로 표시하지 않고(기록 때문에 다음 채집·낚시 입력이 막히지
 * 않는다), 안전 종료가 쓰기가 끝나기를 기다린다. 실패하면 경고만 남긴다.
 */
public final class AsyncDexRecorder implements DexRecorder {
    private final DataSource source;
    private final LifeRecords records;
    private final Consumer<Runnable> background;
    private final Logger logger;

    public AsyncDexRecorder(DataSource source, LifeRecords records, Consumer<Runnable> background, Logger logger) {
        this.source = source;
        this.records = records;
        this.background = background;
        this.logger = logger;
    }

    public static AsyncDexRecorder forPlugin(JavaPlugin plugin, DataSource source, LifeRecords records) {
        return new AsyncDexRecorder(source, records, task -> PlayerTasks.background(plugin, task), plugin.getLogger());
    }

    @Override
    public void record(UUID player, DexContent content, boolean success, Map<String, Integer> items) {
        var granted = Map.copyOf(items); // 호출한 쪽이 맵을 다시 쓰더라도 기록 내용은 지금 값
        try {
            background.accept(() -> write(player, content, success, granted));
        } catch (RuntimeException error) {
            failed(player, content, success, granted, error); // 종료 중이라 예약하지 못한 경우 등
        }
    }

    private void write(UUID player, DexContent content, boolean success, Map<String, Integer> items) {
        try {
            JdbcTransaction.run(source, connection -> {
                records.attempt(connection, player, content, success);
                records.caught(connection, player, content, items);
                return null;
            });
        } catch (Exception error) {
            failed(player, content, success, items, error);
        }
    }

    private void failed(UUID player, DexContent content, boolean success, Map<String, Integer> items, Exception error) {
        logger.log(Level.WARNING, "도감 기록 저장 실패: player=" + player + ", content=" + content.key()
                + ", success=" + success + ", items=" + items, error);
    }
}
