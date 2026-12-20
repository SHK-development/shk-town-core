package kr.shkworld.shktown.listener.workbench;

import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.config.workbench.WorkbenchConfig;
import kr.shkworld.shktown.service.workbench.WorkbenchEngine;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;

/**
 * 설치된 작업대 블록 보호: {@code workbench.yml stations.*.blocks}(좌표는 locations.yml 지점)에 있는 모든 작업대·조리대를
 * 일반 유저가 부수거나, 위에 블록을 놓아 막거나, 폭발·피스톤으로 없앨 수 없다. 처음엔 도마·믹싱볼(COOK-REQ-010)만 보호했으나
 * 화로형 조리대·제작 작업대도 공용 시설이라 함께 보호한다 (QA L3 2026-12-20, PM 지시).
 * 관리자 권한({@code shktown.workbench.admin})은 설치·이동을 위해 예외다. 블록 아래 지지대가 사라져 떨어지는 경우는 다루지 않는다.
 */
public final class WorkbenchBlockGuard implements Listener {
    private static final String ADMIN = "shktown.workbench.admin";

    private final WorkbenchEngine engine;
    private final Messages messages;

    public WorkbenchBlockGuard(WorkbenchEngine engine, Messages messages) {
        this.engine = engine;
        this.messages = messages;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (isStation(event.getBlock()) && !event.getPlayer().hasPermission(ADMIN)) {
            event.setCancelled(true);
            event.getPlayer().sendActionBar(messages.get("workbench.board.protected"));
        }
    }

    /** 작업대 위(바로 위 칸)에 블록을 놓으면 우클릭과 조리대 위 글자가 막힌다. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (isStation(event.getBlock().getRelative(BlockFace.DOWN))
                && !event.getPlayer().hasPermission(ADMIN)) {
            event.setCancelled(true);
            event.getPlayer().sendActionBar(messages.get("workbench.board.protected"));
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        event.blockList().removeIf(this::isStation);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        event.blockList().removeIf(this::isStation);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        if (event.getBlocks().stream().anyMatch(this::isStation)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        if (event.getBlocks().stream().anyMatch(this::isStation)) {
            event.setCancelled(true);
        }
    }

    private boolean isStation(Block block) {
        var key = WorkbenchConfig.blockKey(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
        return engine.config().at(key).isPresent();
    }
}
