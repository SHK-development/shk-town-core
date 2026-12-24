package kr.shkworld.shktown.listener.living;

import kr.shkworld.shktown.core.vitals.Work;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/**
 * 생활 작업의 시작·완료 (POLICIES-POL-089). 각 작업 리스너가 메인 스레드에서 보내고, 배고픔은 이것만 듣는다
 * (작업 리스너는 배고픔을 모른다). START는 취소할 수 있고 취소되면 작업을 시작하지 않는다. 취소한 쪽이 안내를 보낸다.
 * DONE은 작업 한 번을 마쳤을 때(보상 지급 시점) 보낸다. 도구 내구도도 이것만 듣고 닳는다.
 */
public final class LivingWorkEvent extends Event implements Cancellable {
    public enum Stage { START, DONE }

    private static final HandlerList HANDLERS = new HandlerList();
    private final Player player;
    private final Work work;
    private final Stage stage;
    private final String tool;
    private boolean cancelled;

    public LivingWorkEvent(Player player, Work work, Stage stage, String tool) {
        this.player = player;
        this.work = work;
        this.stage = stage;
        this.tool = tool;
    }

    /** 작업을 시작해도 되는가. 아무도 막지 않으면 true. */
    public static boolean start(Player player, Work work, String tool) {
        var event = new LivingWorkEvent(player, work, Stage.START, tool);
        player.getServer().getPluginManager().callEvent(event);
        return !event.isCancelled();
    }

    public static void done(Player player, Work work, String tool) {
        player.getServer().getPluginManager().callEvent(new LivingWorkEvent(player, work, Stage.DONE, tool));
    }

    public Player player() {
        return player;
    }

    public Work work() {
        return work;
    }

    public Stage stage() {
        return stage;
    }

    /** 이 작업에 쓴 도구의 CraftEngine ID. 도구 없이 하는 작업(심기)이면 빈 문자열 */
    public String tool() {
        return tool;
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    /** DONE은 이미 끝난 일이라 취소할 수 없다. */
    @Override
    public void setCancelled(boolean cancel) {
        if (stage == Stage.DONE && cancel) {
            throw new IllegalStateException("완료된 생활 작업은 취소할 수 없습니다");
        }
        this.cancelled = cancel;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
