package kr.shkworld.shktown.listener.alpha;

import kr.shkworld.shktown.service.alpha.PlayEvents;
import org.bukkit.entity.Player;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** 알파 리스너 테스트용: UUID만 답하는 가짜 플레이어와, 기록을 모으는 PlayEvents. */
final class ListenerFixtures {
    private ListenerFixtures() {}

    static Player player(UUID id) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "hashCode" -> id.hashCode();
                    case "equals" -> proxy == args[0];
                    case "toString" -> "Player[" + id + "]";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    /** 부른 순서대로 {@code <kind>|<detail>}을 모은다. */
    static final class Recorded implements PlayEvents {
        final List<String> rows = new ArrayList<>();

        @Override
        public void record(Player player, String kind, String detail) {
            rows.add(kind + "|" + detail);
        }
    }

    /** 손으로 돌리는 시계 (ms). */
    static final class Clock implements java.util.function.LongSupplier {
        long now = 1_000_000;

        @Override
        public long getAsLong() {
            return now;
        }

        void advance(long millis) {
            now += millis;
        }
    }
}
