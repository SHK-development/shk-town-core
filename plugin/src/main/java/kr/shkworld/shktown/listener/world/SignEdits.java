package kr.shkworld.shktown.listener.world;

import io.papermc.paper.event.player.PlayerOpenSignEvent;
import org.bukkit.Material;
import org.bukkit.block.Sign;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;

/**
 * 우클릭이 이미 있는 표지판을 고치는 동작인가 (POL-124). 월드 보호와 농사 구역 보호가 같은 판정을 쓴다.
 * 표지판을 그냥 누르는 것은 다른 플러그인이 쓸 수 있으므로 우클릭 자체는 막지 않는다.
 */
public final class SignEdits {
    private SignEdits() {
    }

    /** 우클릭으로 편집 창을 여는 것. 설치 직후 창은 설치 규칙이, 플러그인이 여는 창은 그 플러그인이 맡는다. */
    public static boolean opensEditor(PlayerOpenSignEvent event) {
        return event.getCause() == PlayerOpenSignEvent.Cause.INTERACT;
    }

    /** 염료·먹물·밀랍으로 글자 색·빛·잠금을 바꾸는 우클릭. 밀랍을 바른 표지판에는 아무것도 바뀌지 않으므로 뺀다. */
    public static boolean restyles(PlayerInteractEvent event) {
        return event.getAction() == Action.RIGHT_CLICK_BLOCK && event.getItem() != null && event.getClickedBlock() != null
                && appliesToSigns(event.getItem().getType())
                && event.getClickedBlock().getState() instanceof Sign sign && !sign.isWaxed();
    }

    static boolean appliesToSigns(Material item) {
        return item == Material.INK_SAC || item == Material.GLOW_INK_SAC || item == Material.HONEYCOMB
                || item.name().endsWith("_DYE");
    }
}
