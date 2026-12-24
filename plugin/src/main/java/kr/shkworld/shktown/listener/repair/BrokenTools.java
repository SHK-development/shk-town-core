package kr.shkworld.shktown.listener.repair;

import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.repair.RepairItems;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.ToDoubleFunction;

/**
 * 고장 난 장비(내구도 0)를 쓰지 못하게 막는다 (repair.md 1.5, REPAIR-REQ-050/051). 기획서가 "고장 난 장비는 사라지지 않고 쓸 수만
 * 없다"고 정했으므로, CraftEngine 장비는 바닐라 파괴 대신 내구도 0 상태로 남는다. 바닐라 장비는 예전처럼 부서진다.
 *
 * <p>막는 행동은 블록 부수기, 공격, 우클릭 사용, 엔티티에 쓰기, 낚시 던지기, 활 쏘기다. 방어구·장착 장비의 능력 감소(REPAIR-REQ-052~054)는
 * 장비 효과 시스템이 아직 없어 이 클래스에 없다.
 */
public final class BrokenTools implements Listener {
    private static final long NOTICE_INTERVAL_MILLIS = 2_000;

    private final JavaPlugin plugin;
    private final Messages messages;
    /** 휴대 장비가 닳지 않을 확률(%). 장비 기능이 없으면 0 */
    private ToDoubleFunction<ItemStack> keep = item -> 0;
    private final Map<UUID, Long> lastNotice = new ConcurrentHashMap<>();

    public BrokenTools(JavaPlugin plugin, Messages messages) {
        this.plugin = plugin;
        this.messages = messages;
    }

    /** 내구성 효과를 잇는다 (ENCH-REQ-016). */
    public void keepDurability(ToDoubleFunction<ItemStack> chance) {
        keep = chance;
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    /** 손에 든 장비가 고장이면 알리고 true. 안내는 같은 플레이어에게 몇 초에 한 번만 보낸다. */
    boolean blocked(Player player, ItemStack held) {
        if (!RepairItems.broken(held)) {
            return false;
        }
        long now = System.currentTimeMillis();
        var previous = lastNotice.get(player.getUniqueId());
        if (previous == null || now - previous >= NOTICE_INTERVAL_MILLIS) {
            lastNotice.put(player.getUniqueId(), now);
            messages.send(player, "repair.broken-use", "item", held.effectiveName());
        }
        return true;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBlockBreak(BlockBreakEvent event) {
        if (blocked(event.getPlayer(), event.getPlayer().getInventory().getItemInMainHand())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onAttack(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Player player && blocked(player, player.getInventory().getItemInMainHand())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onUse(PlayerInteractEvent event) {
        if (event.getAction() == Action.PHYSICAL || event.getItem() == null) {
            return;
        }
        if (blocked(event.getPlayer(), event.getItem())) {
            event.setUseItemInHand(Event.Result.DENY);
        }
    }

    /** 가위로 양털 깎기처럼 엔티티에 도구를 쓰는 행동. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onUseOnEntity(PlayerInteractEntityEvent event) {
        var held = event.getPlayer().getInventory().getItem(event.getHand());
        if (blocked(event.getPlayer(), held)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onFish(PlayerFishEvent event) {
        var hand = event.getHand();
        if (event.getState() == PlayerFishEvent.State.FISHING && blocked(event.getPlayer(), hand == null
                ? event.getPlayer().getInventory().getItemInMainHand() : event.getPlayer().getInventory().getItem(hand))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onShoot(EntityShootBowEvent event) {
        if (event.getEntity() instanceof Player player && event.getBow() != null && blocked(player, event.getBow())) {
            event.setCancelled(true);
        }
    }

    /** CraftEngine 장비는 내구도가 0이 되는 순간 부서지지 않고 0으로 남긴다. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDamage(PlayerItemDamageEvent event) {
        var item = event.getItem();
        // 휴대 장비의 효과는 주손에 있을 때만 켜진다 (ENCH-REQ-003)
        double kept = item.equals(event.getPlayer().getInventory().getItemInMainHand()) ? keep.applyAsDouble(item) : 0;
        if (kept > 0 && ThreadLocalRandom.current().nextDouble() * 100 < kept) {
            event.setCancelled(true);
            return;
        }
        if (CustomItems.id(item).isEmpty() || !(item.getItemMeta() instanceof Damageable meta) || meta.isUnbreakable()) {
            return;
        }
        int max = meta.hasMaxDamage() ? meta.getMaxDamage() : item.getType().getMaxDurability();
        if (max <= 0 || meta.getDamage() + event.getDamage() < max) {
            return;
        }
        event.setCancelled(true);
        item.editMeta(Damageable.class, m -> m.setDamage(max));
        RepairItems.refreshLore(item);
        messages.send(event.getPlayer(), "repair.broken-use", "item", item.effectiveName());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        lastNotice.remove(event.getPlayer().getUniqueId());
    }
}
