package kr.shkworld.shktown.listener.item;

import kr.shkworld.shktown.core.vitals.BuffTimers;
import kr.shkworld.shktown.listener.equipment.EquipmentMenu;
import kr.shkworld.shktown.message.LoreTable;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.vitals.VitalsService;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

import java.util.List;

/**
 * 켜진 버프 목록: 본인 인벤토리(E)의 2x2 제작 결과 칸에 아이콘 하나를 두고, 설명에 버프 이름과 남은 시간을 적는다. 서버는 플레이어가
 * E를 눌렀는지 알 수 없어 버프가 있는 동안 1초마다 고쳐 둔다. 결과 칸은 저장되지 않고 창을 닫거나 나갈 때 돌려주지도 않으므로
 * 아이콘이 가방으로 들어가지 않는다. 꺼내는 클릭만 막으면 된다. 제작 칸에 물건이 있으면 진짜 결과가 보이도록 비켜 준다.
 */
public final class BuffList implements Listener {
    private static final String ICON = "shktown:buff_list";
    private static final int RESULT_SLOT = 0;
    private static final long PERIOD_TICKS = 20;
    private static final NamespacedKey MARK = new NamespacedKey("shktown", "buff_list");

    private final VitalsService vitals;
    private final Messages messages;

    public BuffList(VitalsService vitals, Messages messages) {
        this.vitals = vitals;
        this.messages = messages;
    }

    public void enable(Plugin plugin) {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getScheduler().runTaskTimer(plugin,
                () -> plugin.getServer().getOnlinePlayers().forEach(this::refresh), PERIOD_TICKS, PERIOD_TICKS);
    }

    private void refresh(Player player) {
        // 다른 창이 열려 있거나 크리에이티브이면 2x2 칸이 보이지 않는다
        if (player.getOpenInventory().getType() != InventoryType.CRAFTING
                || !(player.getOpenInventory().getTopInventory() instanceof CraftingInventory grid)) {
            return;
        }
        var result = grid.getResult();
        boolean ours = marked(result);
        var buffs = vitals.buffListShown() ? vitals.buffs(player.getUniqueId()) : List.<BuffTimers.Active>of();
        if (buffs.isEmpty() || !empty(grid)) {
            if (ours) {
                grid.setResult(null);
            }
            return;
        }
        if (ours || result == null || result.isEmpty()) {
            grid.setResult(icon(buffs));
        }
    }

    private ItemStack icon(List<BuffTimers.Active> buffs) {
        long now = System.currentTimeMillis();
        var rows = buffs.stream().map(buff -> {
            var time = BuffTimers.clock(buff.secondsLeft(now));
            return new LoreTable.Line(messages.get("vitals.buff-list-name", "buff", vitals.buffLabel(buff.id())),
                    buff.uses() == null ? messages.get("vitals.buff-list-time", "time", time)
                            : messages.get("vitals.buff-list-uses", "time", time, "uses", buff.uses()));
        }).toList();
        var item = EquipmentMenu.icon(ICON, Material.CLOCK, messages.get("vitals.buff-list"), LoreTable.of(rows));
        item.editPersistentDataContainer(data -> data.set(MARK, PersistentDataType.BOOLEAN, true));
        return item;
    }

    private static boolean empty(CraftingInventory grid) {
        for (var item : grid.getMatrix()) {
            if (item != null && !item.isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private static boolean marked(ItemStack item) {
        return item != null && !item.isEmpty() && item.getPersistentDataContainer().has(MARK);
    }

    /** 꺼내기, 숫자 키 바꾸기, Q 버리기, Shift 클릭을 모두 막는다. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onClick(InventoryClickEvent event) {
        if (event.getRawSlot() == RESULT_SLOT && event.getView().getType() == InventoryType.CRAFTING
                && marked(event.getCurrentItem())) {
            event.setCancelled(true);
        }
    }
}
