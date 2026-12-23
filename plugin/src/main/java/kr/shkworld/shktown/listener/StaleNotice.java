package kr.shkworld.shktown.listener;

import java.util.UUID;
import java.util.function.Consumer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;

/**
 * 다른 곳에서 받은 안내가 새로 연 창에 남지 않게 한다 (개발자 제보 2026-12-24: 창고 NPC의 거절이 다음 NPC의 창에 보였다). 클라이언트는
 * 화면이 닫혀 있을 때만 블록과 NPC를 클릭하므로, 클릭이 오면 그전 안내는 지난 것이다.
 */
public final class StaleNotice implements Listener {
    private final Consumer<UUID> clicked;

    public StaleNotice(Consumer<UUID> clicked) {
        this.clicked = clicked;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onUse(PlayerInteractEvent event) {
        if (event.getAction() != Action.PHYSICAL) {
            clicked.accept(event.getPlayer().getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onUse(PlayerInteractEntityEvent event) {
        clicked.accept(event.getPlayer().getUniqueId());
    }
}
