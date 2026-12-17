package kr.shkworld.shktown.service.alpha;

import kr.shkworld.shktown.core.alpha.PlayEvent;
import kr.shkworld.shktown.core.alpha.PlayEventQueue;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.alpha.PlayEventStorage;
import org.bukkit.entity.Player;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 플레이 이벤트를 대기열에 모았다가 {@link #flush}마다 한꺼번에 DB에 쓴다 (alpha-data.md ADATA-REQ-002). 기록은 메인 스레드의
 * 메모리 작업뿐이고 DB 쓰기는 쓰기 스레드가 한다. 대기열이 가득 차면 새 이벤트를 버린다 (게임 흐름이 우선).
 */
final class PlayEventRecorder implements PlayEvents {
    /** 트랜잭션 하나에 쓰는 최대 건수. */
    static final int BATCH_SIZE = 500;

    private final AlphaDataWriter writer;
    private final PlayEventStorage storage;
    private final PlayEventQueue queue;
    private final LongSupplier clock;
    private final Logger logger;
    private final AtomicLong dropped = new AtomicLong();

    PlayEventRecorder(AlphaDataWriter writer, PlayEventStorage storage, PlayEventQueue queue, LongSupplier clock,
                      Logger logger) {
        this.writer = writer;
        this.storage = storage;
        this.queue = queue;
        this.clock = clock;
        this.logger = logger;
    }

    @Override
    public void record(Player player, String kind, String detail) {
        try {
            var at = player.getLocation();
            var event = new PlayEvent(clock.getAsLong(), player.getUniqueId(), kind, detail, at.getWorld().getName(),
                    at.getBlockX(), at.getBlockY(), at.getBlockZ());
            if (!queue.offer(event)) {
                dropped.incrementAndGet();
            }
        } catch (RuntimeException error) {
            // 잘못된 호출(종류 형식 등)도 게임 흐름을 막지 않는다
            logger.log(Level.WARNING, "[알파 데이터] 이벤트를 기록하지 못했습니다: " + kind, error);
        }
    }

    /** 쌓인 이벤트를 쓰기 스레드에 넘긴다. 없으면 아무것도 하지 않는다. */
    void flush() {
        long lost = dropped.getAndSet(0);
        if (lost > 0) {
            logger.warning("[알파 데이터] 쓰기가 밀려 이벤트 " + lost + "건을 버렸습니다 (DB 상태 확인).");
        }
        if (queue.size() == 0) {
            return;
        }
        writer.write("플레이 이벤트", connection -> {
            for (var batch = queue.drain(BATCH_SIZE); !batch.isEmpty(); batch = queue.drain(BATCH_SIZE)) {
                var rows = batch;
                JdbcTransaction.run(connection, c -> {
                    storage.insertAll(c, rows);
                    return null;
                });
            }
        });
    }
}
