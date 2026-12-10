package kr.shkworld.shktown.event;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.UUID;

/**
 * 튜토리얼 완료 신호 (S14). 콘솔 명령 {@code shktown-tutorial-complete}가 초기 라이센스 지급까지 성공한 뒤 메인 스레드에서
 * 발생한다. 이후 콘텐츠(도축장·농사 안내, 보상 등)가 이 이벤트를 구독한다.
 * 같은 플레이어에게 여러 번 올 수 있다 (명령 재실행). 구독자는 멱등하게 처리해야 한다.
 */
public final class TutorialCompletedEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final UUID player;

    public TutorialCompletedEvent(UUID player) {
        this.player = player;
    }

    public UUID player() {
        return player;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
