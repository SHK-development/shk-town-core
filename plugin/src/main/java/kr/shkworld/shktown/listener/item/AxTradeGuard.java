package kr.shkworld.shktown.listener.item;

import com.artillexstudios.axtrade.api.events.AxTradeCompleteEvent;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.item.Untradable;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.function.BiPredicate;

/**
 * AxTrade 거래 불가 차단의 두 번째 방어선 (첫 번째는 {@link ItemSafetyListener}의 GUI 입력 차단).
 * 거래 확정 직전에 양쪽 슬롯에 거래 불가 아이템이 있으면 거래를 취소한다 (AxTrade가 아이템을 각자에게 돌려준다).
 * AxTrade가 설치된 경우에만 등록한다 (클래스 로딩 방지).
 */
public final class AxTradeGuard implements Listener {
    private final JavaPlugin plugin;
    private final Messages messages;

    private final BiPredicate<Player, ItemStack> kept;

    private AxTradeGuard(JavaPlugin plugin, Messages messages, BiPredicate<Player, ItemStack> kept) {
        this.plugin = plugin;
        this.messages = messages;
        this.kept = kept;
    }

    /** @param kept 거래 불가 표식은 없지만 내놓은 사람이 넘기면 안 되는 아이템 (경찰 장비, 경찰 기획서, 기절한 사람의 도난품) */
    public static void register(JavaPlugin plugin, Messages messages, BiPredicate<Player, ItemStack> kept) {
        plugin.getServer().getPluginManager().registerEvents(new AxTradeGuard(plugin, messages, kept), plugin);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onComplete(AxTradeCompleteEvent event) {
        var trade = event.getTrade();
        var first = trade.getPlayer1();
        var second = trade.getPlayer2();
        if (!hasUntradable(first.getPlayer(), first.getTradeGui().getItems(false))
                && !hasUntradable(second.getPlayer(), second.getTradeGui().getItems(false))) {
            return;
        }
        event.setCancelled(true);
        plugin.getLogger().warning("AxTrade 거래 불가 아이템이 포함된 거래를 취소했습니다: "
                + first.getPlayer().getName() + " <-> " + second.getPlayer().getName());
        notify(first.getPlayer());
        notify(second.getPlayer());
    }

    private void notify(Player player) {
        if (player != null && player.isOnline()) {
            messages.send(player, "item.untradable-blocked");
        }
    }

    private boolean hasUntradable(Player giver, List<ItemStack> items) {
        return items.stream().anyMatch(item -> Untradable.is(item) || kept.test(giver, item));
    }
}
