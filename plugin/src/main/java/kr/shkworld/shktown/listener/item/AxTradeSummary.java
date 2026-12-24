package kr.shkworld.shktown.listener.item;

import com.artillexstudios.axtrade.api.events.AxTradeCompleteEvent;
import com.artillexstudios.axtrade.trade.TradePlayer;
import kr.shkworld.shktown.message.Messages;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * 거래가 끝난 뒤의 요약. 같은 물건은 한 줄로 합치고 이름은 받는 사람의 게임 언어로 보인다. AxTrade 자체 요약은 영어 이름이 칸마다
 * 따로 나와서 끈다(AxTrade config.yml {@code enable-trade-summaries: false}).
 */
public final class AxTradeSummary implements Listener {
    private final JavaPlugin plugin;
    private final Messages messages;

    private AxTradeSummary(JavaPlugin plugin, Messages messages) {
        this.plugin = plugin;
        this.messages = messages;
    }

    public static void register(JavaPlugin plugin, Messages messages) {
        plugin.getServer().getPluginManager().registerEvents(new AxTradeSummary(plugin, messages), plugin);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onComplete(AxTradeCompleteEvent event) {
        var first = event.getTrade().getPlayer1();
        var second = event.getTrade().getPlayer2();
        var fromFirst = given(first);
        var fromSecond = given(second);
        // AxTrade의 "거래 완료" 줄 다음에 나오도록 한 틱 뒤에 보낸다
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            tell(first.getPlayer(), fromSecond, fromFirst);
            tell(second.getPlayer(), fromFirst, fromSecond);
        });
    }

    private void tell(Player player, List<Component> got, List<Component> gave) {
        send(player, "item.trade-got", got);
        send(player, "item.trade-gave", gave);
    }

    private void send(Player player, String key, List<Component> parts) {
        if (!parts.isEmpty() && player.isOnline()) {
            messages.send(player, key, "list", Component.join(JoinConfiguration.commas(true), parts));
        }
    }

    /** 이 사람이 내놓은 물건과 돈. */
    private List<Component> given(TradePlayer side) {
        var parts = new ArrayList<Component>();
        merge(side.getTradeGui().getItems(false)).forEach((item, amount) ->
                parts.add(messages.get("item.trade-item", "item", item.effectiveName(), "amount", String.format("%,d", amount))));
        long money = AxTradeLedger.vault(side);
        if (money > 0) {
            parts.add(messages.get("item.trade-money", "amount", String.format("%,d", money)));
        }
        return parts;
    }

    /** 같은 물건의 수를 합친다. 처음 나온 순서를 지킨다. */
    private static LinkedHashMap<ItemStack, Integer> merge(List<ItemStack> items) {
        var merged = new LinkedHashMap<ItemStack, Integer>();
        for (var item : items) {
            if (item != null && !item.isEmpty()) {
                merged.merge(item.asOne(), item.getAmount(), Integer::sum);
            }
        }
        return merged;
    }
}
