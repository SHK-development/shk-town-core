package kr.shkworld.shktown.service.living;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * 메인 스레드에서만 계산할 수 있는 글자(인벤토리·잔액)를 다른 스레드에도 내준다. DeluxeMenus는 메뉴를 열 때와 갱신할 때
 * placeholder를 비동기로 부른다: 그때는 계산을 메인 스레드에 맡기고 직전 값을 돌려준다.
 */
final class MainThreadText {
    private static final long TTL_MILLIS = 500;

    private record Key(UUID player, String name) {}

    private record Shown(String text, long at) {}

    private final BooleanSupplier onMain;
    private final Executor main;
    private final LongSupplier clock;
    private final Map<Key, Shown> shown = new ConcurrentHashMap<>();
    private final Set<Key> pending = ConcurrentHashMap.newKeySet();

    MainThreadText(BooleanSupplier onMain, Executor main, LongSupplier clock) {
        this.onMain = onMain;
        this.main = main;
        this.clock = clock;
    }

    /** @param compute 메인 스레드에서 실행된다 */
    String text(UUID player, String name, Supplier<String> compute) {
        var key = new Key(player, name);
        if (onMain.getAsBoolean()) {
            return store(key, compute.get());
        }
        var last = shown.get(key);
        if ((last == null || clock.getAsLong() - last.at() >= TTL_MILLIS) && pending.add(key)) {
            try {
                main.execute(() -> {
                    try {
                        store(key, compute.get());
                    } finally {
                        pending.remove(key);
                    }
                });
            } catch (RuntimeException error) {
                // 종료 중이면 맡길 수 없다.
                pending.remove(key);
            }
        }
        return last == null ? StatusCache.LOADING : last.text();
    }

    void forget(UUID player) {
        shown.keySet().removeIf(key -> key.player().equals(player));
    }

    private String store(Key key, String text) {
        shown.put(key, new Shown(text, clock.getAsLong()));
        return text;
    }
}
