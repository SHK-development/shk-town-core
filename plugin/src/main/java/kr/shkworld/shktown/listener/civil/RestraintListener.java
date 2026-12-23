package kr.shkworld.shktown.listener.civil;

import kr.shkworld.shktown.core.civil.Restraints;
import kr.shkworld.shktown.core.civil.Restraints.State;
import kr.shkworld.shktown.listener.living.LivingWorkEvent;
import kr.shkworld.shktown.message.Messages;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event.Result;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.EnumSet;
import java.util.Set;

/**
 * 무방비이거나 체포된 사람을 그 자리에 묶는다 (CIVIL-REQ-031·032). 시선과 채팅은 자유롭다. 접속을 끊으면 풀린다.
 *
 * <p>도난품을 버리거나 상자, 거래 창으로 옮겨 압수를 피하지 못하게 물건도 움직이지 못한다.
 */
public final class RestraintListener implements Listener {
    /** 스스로 벗어나는 순간이동. 버스가 정류장에 내려 주는 것처럼 서버가 옮기는 것은 막지 않는다. */
    private static final Set<TeleportCause> ESCAPES = EnumSet.of(TeleportCause.COMMAND, TeleportCause.ENDER_PEARL,
            TeleportCause.CONSUMABLE_EFFECT, TeleportCause.NETHER_PORTAL, TeleportCause.END_PORTAL, TeleportCause.END_GATEWAY);
    private static final long TICKS = 10;

    private final Restraints restraints;
    private final Messages messages;

    public RestraintListener(Restraints restraints, Messages messages) {
        this.restraints = restraints;
        this.messages = messages;
    }

    public void enable(JavaPlugin plugin) {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getScheduler().runTaskTimer(plugin, () -> {
            for (var id : restraints.players()) {
                var player = plugin.getServer().getPlayer(id);
                if (player != null && held(player)) {
                    tell(player);
                }
            }
        }, TICKS, TICKS);
    }

    private boolean held(Player player) {
        return restraints.state(player.getUniqueId(), System.currentTimeMillis()) != State.FREE;
    }

    private void tell(Player player) {
        long now = System.currentTimeMillis();
        long seconds = (restraints.remaining(player.getUniqueId(), now) + 999) / 1000;
        player.sendActionBar(restraints.state(player.getUniqueId(), now) == State.ARRESTED
                ? messages.get("civil.tools.held", "seconds", seconds)
                : messages.get("civil.tools.helpless", "seconds", seconds));
    }

    private void refuse(Player player, Cancellable event) {
        if (held(player)) {
            event.setCancelled(true);
            tell(player);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (!event.hasChangedPosition() || !held(event.getPlayer())) {
            return;
        }
        var from = event.getFrom();
        var to = event.getTo();
        var kept = from.clone();
        kept.setYaw(to.getYaw());
        kept.setPitch(to.getPitch());
        if (to.getY() < from.getY()) {
            kept.setY(to.getY()); // 공중에서 묶이면 바닥까지는 떨어진다
        }
        event.setTo(kept);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        if (ESCAPES.contains(event.getCause())) {
            refuse(event.getPlayer(), event);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onVehicleEnter(VehicleEnterEvent event) {
        if (event.getEntered() instanceof Player player) {
            refuse(player, event);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onAttack(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Player player) {
            refuse(player, event);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onWork(LivingWorkEvent event) {
        if (event.stage() == LivingWorkEvent.Stage.START) {
            refuse(event.player(), event);
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onInteract(PlayerInteractEvent event) {
        if (held(event.getPlayer())) {
            event.setUseInteractedBlock(Result.DENY);
            event.setUseItemInHand(Result.DENY);
            tell(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        refuse(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onConsume(PlayerItemConsumeEvent event) {
        refuse(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        refuse(event.getPlayer(), event);
    }

    /** 창고처럼 클릭을 스스로 처리하는 창도 있으므로 새 창이 열리지 않게 한다. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        if (event.getPlayer() instanceof Player player) {
            refuse(player, event);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            refuse(player, event);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            refuse(player, event);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        restraints.release(event.getPlayer().getUniqueId());
    }
}
