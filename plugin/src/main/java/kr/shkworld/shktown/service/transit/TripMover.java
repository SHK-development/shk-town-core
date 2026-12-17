package kr.shkworld.shktown.service.transit;

import kr.shkworld.shktown.core.transit.Station;
import org.bukkit.entity.Player;

import java.util.function.Consumer;

/**
 * 요금을 받은 뒤 실제로 플레이어를 옮기는 쪽. {@code done}은 메인 스레드에서 정확히 한 번 불려야 한다.
 * 실패해도 플레이어는 출발 위치에 있어야 한다 (요금 환불의 전제).
 */
@FunctionalInterface
public interface TripMover {
    void move(Player player, Station to, int searchRange, Consumer<TripFareService.Move> done);
}
