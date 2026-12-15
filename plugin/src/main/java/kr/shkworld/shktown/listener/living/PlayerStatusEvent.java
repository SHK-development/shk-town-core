package kr.shkworld.shktown.listener.living;

import java.util.UUID;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/**
 * 메뉴 상태(`%shktown_status_*%`)에 영향을 주는 거래의 시작·끝 (2026-12-15 공동 검수 D2). 메인 스레드에서 부른다.
 * BEGIN부터 END까지 메뉴는 거래 전 값을 유지하고(완료 전 성공 표시 금지), END 직후 DB에서 다시 읽는다.
 * BEGIN 뒤에는 성공·실패·오류 어느 경로로 끝나든 END를 보낸다. 빠뜨려도 상태 캐시가 일정 시간 뒤 스스로 푼다.
 */
public final class PlayerStatusEvent extends Event {
    public enum Phase { BEGIN, END }

    private static final HandlerList HANDLERS = new HandlerList();
    private final UUID player;
    private final Phase phase;

    public PlayerStatusEvent(UUID player, Phase phase) {
        this.player = player;
        this.phase = phase;
    }

    public UUID player() {
        return player;
    }

    public Phase phase() {
        return phase;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
