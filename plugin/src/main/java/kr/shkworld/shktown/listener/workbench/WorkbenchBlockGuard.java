package kr.shkworld.shktown.listener.workbench;

import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.workbench.ClickCookingBoard;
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
 * 도마·믹싱볼 블록 보호 (COOK-REQ-010): 일반 유저가 부수거나, 위에 블록을 놓아 막거나, 폭발·피스톤으로 없앨 수 없다.
 * 관리자 권한({@code shktown.workbench.admin})은 설치·이동을 위해 예외다. 블록 아래 지지대가 사라져 떨어지는 경우는 다루지 않는다.
 */
public final class WorkbenchBlockGuard implements Listener {
    private static final String ADMIN = "shktown.workbench.admin";

    private final ClickCookingBoard board;
    private final Messages messages;

    public WorkbenchBlockGuard(ClickCookingBoard board, Messages messages) {
        this.board = board;
        this.messages = messages;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (board.boardAt(event.getBlock()).isPresent() && !event.getPlayer().hasPermission(ADMIN)) {
            event.setCancelled(true);
            event.getPlayer().sendActionBar(messages.get("workbench.board.protected"));
        }
    }

    /** 조리대 위(바로 위 칸)에 블록을 놓으면 우클릭과 조리대 위 글자가 막힌다. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (board.boardAt(event.getBlock().getRelative(BlockFace.DOWN)).isPresent()
                && !event.getPlayer().hasPermission(ADMIN)) {
            event.setCancelled(true);
            event.getPlayer().sendActionBar(messages.get("workbench.board.protected"));
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        event.blockList().removeIf(block -> board.boardAt(block).isPresent());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        event.blockList().removeIf(block -> board.boardAt(block).isPresent());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        if (event.getBlocks().stream().anyMatch(this::isBoard)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        if (event.getBlocks().stream().anyMatch(this::isBoard)) {
            event.setCancelled(true);
        }
    }

    private boolean isBoard(Block block) {
        return board.boardAt(block).isPresent();
    }
}
