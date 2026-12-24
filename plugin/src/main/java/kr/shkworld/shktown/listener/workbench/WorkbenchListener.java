package kr.shkworld.shktown.listener.workbench;

import kr.shkworld.shktown.config.workbench.WorkbenchConfig;
import kr.shkworld.shktown.core.workbench.StopReason;
import kr.shkworld.shktown.listener.living.LicenseGradeChangedEvent;
import kr.shkworld.shktown.service.workbench.WorkbenchEngine;
import kr.shkworld.shktown.service.workbench.WorkbenchView;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.EquipmentSlot;

/** 작업대 블록 우클릭으로 열기, 클릭 조리 작업대 좌클릭 세기, 퇴장·사망·월드 이동 시 닫기, 피격 시 멈춤(설정한 직업만), 승급 시 등급 갱신. */
public final class WorkbenchListener implements Listener {
    private final WorkbenchEngine engine;
    private final WorkbenchScreens screens;
    private final java.util.function.Predicate<org.bukkit.inventory.ItemStack> handledElsewhere;

    private final java.util.function.Predicate<Player> personFirst;

    /**
     * @param handledElsewhere 손에 든 아이템을 다른 기능이 우클릭으로 쓰면 true (자격증 장착)
     * @param personFirst 작업대 앞에 선 사람을 누른 우클릭이면 true (프로필)
     */
    public WorkbenchListener(WorkbenchEngine engine, WorkbenchScreens screens,
                             java.util.function.Predicate<org.bukkit.inventory.ItemStack> handledElsewhere,
                             java.util.function.Predicate<Player> personFirst) {
        this.personFirst = personFirst;
        this.engine = engine;
        this.screens = screens;
        this.handledElsewhere = handledElsewhere;
    }

    /** 클릭 조리 작업대(도마·믹싱볼)의 좌클릭: 진행 중이면 클릭 횟수로 센다 (COOK-REQ-010). 블록을 부수려는 동작은 막는다. */
    @EventHandler(priority = EventPriority.HIGH)
    public void onLeftClick(PlayerInteractEvent event) {
        if (event.getAction() != Action.LEFT_CLICK_BLOCK || event.getHand() != EquipmentSlot.HAND
                || event.getClickedBlock() == null) {
            return;
        }
        var block = event.getClickedBlock();
        var key = WorkbenchConfig.blockKey(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
        engine.config().at(key).ifPresent(placed -> {
            if (engine.click(event.getPlayer(), placed, block.getLocation())) {
                event.setCancelled(true);
            }
        });
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getHand() != EquipmentSlot.HAND
                || event.getClickedBlock() == null
                || handledElsewhere.test(event.getPlayer().getInventory().getItemInMainHand()) || personFirst.test(event.getPlayer())) {
            return;
        }
        var block = event.getClickedBlock();
        var key = WorkbenchConfig.blockKey(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
        engine.config().at(key).ifPresent(placed -> {
            if (placed.station().clickCooking()) {
                return; // 도마·믹싱볼은 화면 없이 ClickCookingListener가 우클릭을 처리한다
            }
            if (event.getPlayer().isSneaking()) {
                // 화로·조합대처럼 원래 화면이 있는 블록을 작업대로 써도 그 화면은 열리지 않게 한다.
                event.setUseInteractedBlock(Event.Result.DENY);
                return;
            }
            event.setCancelled(true);
            var station = placed.station().id();
            engine.open(event.getPlayer(), station, block.getLocation().toCenterLocation(), screens.of(station));
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        engine.quit(event.getPlayer().getUniqueId());
    }

    /** 접속: 조리대에 남은 투입물을 돌려받는다 (서버 비정상 종료·접속 끊김 뒤). */
    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        engine.joined(event.getPlayer());
    }

    /** 부활: 죽어 있는 동안 못 돌려준 투입물을 돌려받는다. */
    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        engine.respawned(event.getPlayer());
    }

    /**
     * 실제로 죽었을 때만 닫는다 (투입물은 부활 때 돌려준다). 가상 체력(HealthService)은 Minecraft 사망을 취소하고 체력을 채워
     * 되살리므로, 취소된 사망에 닫으면 부활 이벤트가 오지 않아 재접속 전까지 투입물이 돌아오지 않는다 (QA CC-cc_die 2026-12-20).
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        engine.close(event.getPlayer().getUniqueId(), StopReason.CLOSED, true);
    }

    @EventHandler
    public void onWorld(PlayerChangedWorldEvent event) {
        engine.close(event.getPlayer().getUniqueId(), StopReason.MOVED_AWAY, true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMove(org.bukkit.event.player.PlayerMoveEvent event) {
        // 순간이동(/spawn·시청 이동권·관리자 tp)은 막지 않는다. 작업대에서 멀어지면 기존 거리 확인이 MOVED_AWAY로 멈춘다 (QA R-1)
        if (event instanceof org.bukkit.event.player.PlayerTeleportEvent) {
            return;
        }
        if (event.hasChangedPosition() && engine.movementLocked(event.getPlayer().getUniqueId())) {
            event.setCancelled(true); // 시선은 돌릴 수 있고 자리만 고정한다
        }
    }

    /** 가상 체력(HealthService)이 HIGHEST에서 바닐라 피해를 0으로 바꾸므로 그 전(HIGH)에 본다 (QA 2026-12-20). */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(org.bukkit.event.entity.EntityDamageEvent event) {
        if (event.getEntity() instanceof org.bukkit.entity.Player player && event.getFinalDamage() > 0) {
            engine.damaged(player);
        }
    }

    @EventHandler
    public void onGrade(LicenseGradeChangedEvent event) {
        engine.refreshGrade(event.player(), event.license());
    }
}
