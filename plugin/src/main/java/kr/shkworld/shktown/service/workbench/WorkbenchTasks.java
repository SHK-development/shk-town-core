package kr.shkworld.shktown.service.workbench;

import org.bukkit.plugin.java.JavaPlugin;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * 작업대의 DB 작업을 비동기로 하고 결과를 메인 스레드에서 받는다 ({@link WorkbenchEngine}에서 분리, T-CORE-020).
 * PlayerTasks와 같은 규칙 (T-CORE-022): 대기 수는 결과 콜백이 끝난 뒤에 줄고(안전 종료가 후속 처리까지 기다린다),
 * 종료 중이라 후속 처리를 하지 못한 결과는 로그로 남긴다.
 */
final class WorkbenchTasks {
    interface Query<T> {
        T get() throws Exception;
    }

    private final JavaPlugin plugin;
    private final AtomicInteger pending = new AtomicInteger();

    WorkbenchTasks(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    /** 진행 중인 비동기 기록 수 (안전 종료 대기용). */
    int pending() {
        return pending.get();
    }

    <T> void async(Query<T> query, Consumer<T> success, Runnable failure) {
        pending.incrementAndGet();
        try {
            plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
                T value = null;
                boolean ok;
                try {
                    value = query.get();
                    ok = true;
                } catch (Exception e) {
                    ok = false;
                    plugin.getLogger().log(Level.WARNING, "작업대 DB 작업 실패", e);
                }
                T result = value;
                boolean succeeded = ok;
                if (!plugin.isEnabled()) {
                    dropped(succeeded);
                    pending.decrementAndGet();
                    return;
                }
                try {
                    plugin.getServer().getScheduler().runTask(plugin, () -> {
                        try {
                            if (!plugin.isEnabled()) {
                                dropped(succeeded);
                            } else if (succeeded) {
                                success.accept(result);
                            } else {
                                failure.run();
                            }
                        } finally {
                            pending.decrementAndGet();
                        }
                    });
                } catch (RuntimeException e) {
                    dropped(succeeded); // 그 사이 플러그인이 꺼져 예약이 거부됨
                    pending.decrementAndGet();
                }
            });
        } catch (RuntimeException e) {
            pending.decrementAndGet();
            throw e;
        }
    }

    /** DB 작업은 끝났지만 종료 중이라 메인 스레드 후속 처리(안내·재료 반환 등)를 하지 않았다. 운영자가 대조할 수 있게 남긴다. */
    private void dropped(boolean succeeded) {
        plugin.getLogger().warning("종료 중이라 작업대 DB 작업 결과의 후속 처리를 하지 않았습니다: 작업 " + (succeeded ? "성공" : "실패"));
    }
}
