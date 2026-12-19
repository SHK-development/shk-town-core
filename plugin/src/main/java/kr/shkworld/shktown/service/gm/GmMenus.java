package kr.shkworld.shktown.service.gm;

import kr.shkworld.shktown.message.Messages;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * GM 화면 메뉴 열기 (T-CORE-037). 메뉴는 Glyphwork가 그리고, Core는 콘솔 명령({@code /shkui open}: GM의 글꼴 변형을 고른다)으로 연다.
 * 메뉴 이름과 여는 명령은 config.yml {@code gm.menu}·{@code gm.confirm-menu}·{@code gm.menu-command}.
 */
public final class GmMenus {
    private final JavaPlugin plugin;
    private final Messages messages;

    public GmMenus(JavaPlugin plugin, Messages messages) {
        this.plugin = plugin;
        this.messages = messages;
    }

    /** 조회 화면. */
    public void main(Player gm) {
        open(gm, plugin.getConfig().getString("gm.menu", "shk-gm"));
    }

    /** 실행 확인 화면 (대상·내용·사유를 보여 주고 사유를 고르게 한다). */
    public void confirm(Player gm) {
        open(gm, plugin.getConfig().getString("gm.confirm-menu", "shk-gm-confirm"));
    }

    private void open(Player gm, String configured) {
        var menu = configured == null ? "" : configured.trim();
        var template = plugin.getConfig().getString("gm.menu-command", "shkui open {menu} {player}").trim();
        if (menu.isEmpty() || template.isEmpty()) {
            gm.sendMessage(messages.get("gm.menu-unavailable", "menu", menu));
            return;
        }
        var command = template.replace("{menu}", menu).replace("{player}", gm.getName());
        if (!plugin.getServer().dispatchCommand(plugin.getServer().getConsoleSender(), command)) {
            gm.sendMessage(messages.get("gm.menu-unavailable", "menu", menu));
        }
    }
}
