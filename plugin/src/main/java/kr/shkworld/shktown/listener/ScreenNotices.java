package kr.shkworld.shktown.listener;

import kr.shkworld.shktown.integration.glyphwork.OpenScreen;
import kr.shkworld.shktown.service.phone.PhoneToast;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 안내를 열린 화면에만 보일지 채팅으로 보낼지 정한다 (개발자 2026-12-24: 화면에 보이는 결과를 채팅에 또 띄우지 않는다).
 * 누른 단추가 화면을 닫거나 쪽을 바꾸는 일이 많아, 화면이 정리된 뒤에 실제로 보이는지 확인한다. 칸이 없거나 다 들어가지 않으면 그때 채팅으로
 * 보낸다. 그래서 어느 쪽에도 나오지 않는 안내는 없다.
 */
public final class ScreenNotices {
    /** 누른 뒤 화면이 닫히거나 다시 열리거나 쪽이 바뀔 때까지 기다리는 시간. */
    private static final int SETTLE_TICKS = 4;

    private final JavaPlugin plugin;
    private final OpenScreen screen;
    private final PhoneToast toast;
    private final MenuNotice menus;

    public ScreenNotices(JavaPlugin plugin, OpenScreen screen, PhoneToast toast, MenuNotice menus) {
        this.plugin = plugin;
        this.screen = screen;
        this.toast = toast;
        this.menus = menus;
    }

    /** {@code Messages.onScreen}에 연결한다. 어느 스레드에서나 불린다. @return 맡았으면 true (채팅에 보내지 않는다) */
    public boolean take(Player player, Component message) {
        if (!plugin.isEnabled() || clickable(message)) {
            return false;
        }
        var scheduler = plugin.getServer().getScheduler();
        if (!plugin.getServer().isPrimaryThread()) {
            scheduler.runTask(plugin, () -> {
                if (!take(player, message)) {
                    player.sendMessage(message);
                }
            });
            return true;
        }
        if (!screen.open(player) && !menus.near(player)) {
            return false;
        }
        int sentAt = plugin.getServer().getCurrentTick();
        scheduler.runTaskLater(plugin, () -> {
            if (player.isOnline() && !menus.shows(player, message, sentAt) && !toast.visible(player.getUniqueId(),
                    PlainTextComponentSerializer.plainText().serialize(message), () -> screen.redraw(player))) {
                player.sendMessage(message);
            }
        }, SETTLE_TICKS);
        return true;
    }

    /** 채팅에서 눌러야 하는 글은 화면 안에서 누를 수 없다. */
    static boolean clickable(Component message) {
        return message.clickEvent() != null || message.children().stream().anyMatch(ScreenNotices::clickable);
    }
}
