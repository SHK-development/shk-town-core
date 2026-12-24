package kr.shkworld.shktown.listener.item;

import com.artillexstudios.axtrade.api.events.AxTradeCompleteEvent;
import com.artillexstudios.axtrade.trade.Trades;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.item.Untradable;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.function.BiPredicate;

/**
 * AxTrade 거래 창의 거래 불가 차단. 넘기면 안 되는 아이템은 창에 올라가지 않고, 거래 확정 직전에도 양쪽 슬롯을 다시 보아
 * 하나라도 있으면 거래를 취소한다 (AxTrade가 아이템을 각자에게 돌려준다).
 *
 * <p>Shift+클릭은 AxTrade가 이벤트 안에서 직접 옮기고 취소 여부를 보지 않는다 (1.28.2 확인). 그래서 {@link ItemSafetyListener}로는
 * 막을 수 없고, AxTrade가 보는 동안만 그 칸을 비워 두었다가 바로 되돌린다.
 * AxTrade가 설치된 경우에만 등록한다 (클래스 로딩 방지).
 */
public final class AxTradeGuard implements Listener {
    private final JavaPlugin plugin;
    private final Messages messages;

    private final BiPredicate<Player, ItemStack> kept;
    /** Shift+클릭을 AxTrade가 처리하는 동안 칸에서 빼 둔 아이템. 같은 이벤트 안에서 되돌린다. */
    private ItemStack held;

    private AxTradeGuard(JavaPlugin plugin, Messages messages, BiPredicate<Player, ItemStack> kept) {
        this.plugin = plugin;
        this.messages = messages;
        this.kept = kept;
    }

    /** @param kept 거래 불가 표식은 없지만 내놓은 사람이 넘기면 안 되는 아이템 (경찰 장비, 경찰 기획서, 기절한 사람의 도난품) */
    public static void register(JavaPlugin plugin, Messages messages, BiPredicate<Player, ItemStack> kept) {
        plugin.getServer().getPluginManager().registerEvents(new AxTradeGuard(plugin, messages, kept), plugin);
    }

    /** AxTrade(NORMAL)보다 먼저: 올리면 안 되는 아이템의 Shift+클릭이면 빈 칸을 누른 것처럼 보이게 한다. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void hideFromTrade(InventoryClickEvent event) {
        held = null;
        if (event.isShiftClick() && event.getWhoClicked() instanceof Player player && Trades.isTrading(player)
                && event.getClickedInventory() == player.getInventory() && refused(player, event.getCurrentItem())) {
            held = event.getCurrentItem();
            event.setCancelled(true);
            event.setCurrentItem(null);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void putBack(InventoryClickEvent event) {
        if (held != null && event.getWhoClicked() instanceof Player player) {
            event.setCurrentItem(held);
            held = null;
            event.setCancelled(true);
            deny(player);
        }
    }

    /** 커서·숫자키·보조 손으로 거래 창에 올려놓기. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlace(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player) || !Trades.isTrading(player)
                || event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        var swapped = event.getClick() == ClickType.NUMBER_KEY ? player.getInventory().getItem(event.getHotbarButton())
                : event.getClick() == ClickType.SWAP_OFFHAND ? player.getInventory().getItemInOffHand() : null;
        if (refused(player, event.getCursor()) || refused(player, swapped)) {
            event.setCancelled(true);
            deny(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        int size = event.getView().getTopInventory().getSize();
        if (event.getWhoClicked() instanceof Player player && Trades.isTrading(player)
                && event.getRawSlots().stream().anyMatch(slot -> slot < size) && refused(player, event.getOldCursor())) {
            event.setCancelled(true);
            deny(player);
        }
    }

    private void deny(Player player) {
        player.sendActionBar(messages.get("item.untradable-blocked"));
    }

    private boolean refused(Player giver, ItemStack item) {
        return item != null && !item.isEmpty() && (Untradable.is(item) || kept.test(giver, item));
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
        return items.stream().anyMatch(item -> refused(giver, item));
    }
}
