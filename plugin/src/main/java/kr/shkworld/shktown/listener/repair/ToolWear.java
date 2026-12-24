package kr.shkworld.shktown.listener.repair;

import kr.shkworld.shktown.core.vitals.Work;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.listener.living.LivingWorkEvent;
import kr.shkworld.shktown.service.repair.RepairItems;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 채집 도구가 닳는 규칙 (repair.md REPAIR-REQ-055). 생활 작업에 한 번 성공할 때만 repair.yml {@code work-wear}만큼 닳고,
 * 실패하거나 중간에 멈추면 닳지 않는다. 닳게 하는 일은 서버의 내구도 처리(PlayerItemDamageEvent)를 거치므로 내구성 인첸트와
 * 고장 규칙({@link BrokenTools})이 그대로 적용된다.
 *
 * <p>바닐라와 CustomFishing도 도구를 닳게 한다: 칼은 때릴 때마다, 낫은 부술 때, 낚싯대는 놓치거나 찌가 땅에 걸릴 때다.
 * 그 소모는 막아 한 번에 두 번 닳거나 실패했는데 닳는 일이 없게 한다. 메인 스레드에서만 부른다.
 */
public final class ToolWear implements Listener {
    private final JavaPlugin plugin;
    private final BrokenTools broken;
    private Map<Work, Integer> amounts;
    /** 이 틱에 때리거나 부순 플레이어 → 틱 */
    private final Map<UUID, Integer> striking = new HashMap<>();
    private boolean wearing;

    public ToolWear(JavaPlugin plugin, BrokenTools broken, Map<Work, Integer> amounts) {
        this.plugin = plugin;
        this.broken = broken;
        this.amounts = amounts;
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    /** /shktown reload repair */
    public void reload(Map<Work, Integer> next) {
        amounts = next;
    }

    /** 고장 난 도구로는 시작하지 못한다. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onStart(LivingWorkEvent event) {
        if (event.stage() != LivingWorkEvent.Stage.START || event.tool().isEmpty()) {
            return;
        }
        var player = event.player();
        var tool = find(player, event.tool());
        if (tool != null && broken.blocked(player, tool)) {
            event.setCancelled(true);
        } else if (event.work() == Work.SLAUGHTER || event.work() == Work.FARMING) {
            striking.put(player.getUniqueId(), plugin.getServer().getCurrentTick());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDone(LivingWorkEvent event) {
        int amount = amounts.getOrDefault(event.work(), 0);
        if (event.stage() != LivingWorkEvent.Stage.DONE || event.tool().isEmpty() || amount <= 0) {
            return;
        }
        var tool = find(event.player(), event.tool());
        if (tool == null || RepairItems.broken(tool)) {
            return;
        }
        wearing = true;
        try {
            event.player().damageItemStack(tool, amount);
        } finally {
            wearing = false;
        }
        if (RepairItems.worn(tool)) {
            RepairItems.refreshLore(tool);
        }
    }

    /** 작업 성공이 아닌 소모를 막는다. {@link BrokenTools}가 판정하기 전에 불리도록 먼저 등록한다. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onOtherWear(PlayerItemDamageEvent event) {
        if (wearing || CustomItems.id(event.getItem()).isEmpty()) {
            return;
        }
        var player = event.getPlayer();
        var tick = striking.get(player.getUniqueId());
        boolean struck = tick != null && tick == plugin.getServer().getCurrentTick()
                && event.getItem().equals(player.getInventory().getItemInMainHand());
        if (struck || event.getItem().getType() == Material.FISHING_ROD) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        striking.remove(event.getPlayer().getUniqueId());
    }

    /** 작업에 쓴 도구. 보상을 저장하는 사이 손을 바꿨을 수 있어 손에 없으면 가방에서 찾는다. */
    private static ItemStack find(Player player, String id) {
        var inventory = player.getInventory();
        var held = inventory.getItemInMainHand();
        if (CustomItems.id(held).equals(id)) {
            return held;
        }
        for (var item : inventory.getContents()) {
            if (item != null && !item.isEmpty() && CustomItems.id(item).equals(id)) {
                return item;
            }
        }
        return null;
    }
}
