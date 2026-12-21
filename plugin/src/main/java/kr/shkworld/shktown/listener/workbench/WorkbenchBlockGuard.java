package kr.shkworld.shktown.listener.workbench;

import kr.shkworld.shktown.config.workbench.WorkbenchConfig;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.workbench.WorkbenchEngine;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.Directional;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPistonEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.function.Predicate;

/**
 * 설치된 작업대 블록 보호: {@code workbench.yml stations.*.blocks}(좌표는 locations.yml 지점)에 있는 모든 작업대·조리대를
 * 일반 유저가 부수거나, 위에 블록을 놓아 막거나, 폭발·피스톤·엔티티로 없앨 수 없다. 처음엔 도마·믹싱볼(COOK-REQ-010)만 보호했으나
 * 화로형 조리대·제작 작업대도 공용 시설이라 함께 보호한다 (QA L3 2026-12-20, PM 지시).
 * 위 칸(우클릭·조리대 위 글자 자리)은 직접 설치, 2칸 블록의 윗부분, 떨어지는 블록·엔더맨, 피스톤으로 밀거나 당겨 넣기를 모두 막는다
 * (QA L2 권고 2026-12-21). 관리자 권한({@code shktown.workbench.admin})은 설치·이동을 위해 예외다.
 * 블록 아래 지지대가 사라져 떨어지는 경우와 양동이·디스펜서로 붓는 액체는 다루지 않는다 (액체는 우클릭을 막지 않는다).
 */
public final class WorkbenchBlockGuard implements Listener {
    private static final String ADMIN = "shktown.workbench.admin";

    private final Predicate<String> stationAt;
    private final Messages messages;

    public WorkbenchBlockGuard(WorkbenchEngine engine, Messages messages) {
        this(key -> engine.config().at(key).isPresent(), messages);
    }

    /** @param stationAt {@link WorkbenchConfig#blockKey} 좌표에 작업대가 설치되어 있는지 */
    WorkbenchBlockGuard(Predicate<String> stationAt, Messages messages) {
        this.stationAt = stationAt;
        this.messages = messages;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (isStation(event.getBlock()) && !event.getPlayer().hasPermission(ADMIN)) {
            refuse(event.getPlayer());
            event.setCancelled(true);
        }
    }

    /** 작업대 위(바로 위 칸)에 블록을 놓으면 우클릭과 조리대 위 글자가 막힌다. 문·침대처럼 2칸인 블록은 다른 칸도 본다. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (event.getPlayer().hasPermission(ADMIN)) {
            return;
        }
        boolean covers = isTopOfStation(event.getBlock());
        if (!covers && event instanceof BlockMultiPlaceEvent multi) {
            covers = multi.getReplacedBlockStates().stream().map(BlockState::getBlock).anyMatch(this::isTopOfStation);
        }
        if (covers) {
            refuse(event.getPlayer());
            event.setCancelled(true);
        }
    }

    /**
     * 엔티티가 블록을 바꾼다: 작업대 자체는 바꾸지 못하고(엔더맨이 집어 가기 등), 위 칸에 블록이 생기지 못한다
     * (떨어지는 모래·모루가 내려앉기, 엔더맨이 내려놓기). 떨어지던 블록은 취소하면 서버가 없애므로 아이템으로 떨어뜨린다.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        var block = event.getBlock();
        boolean blocked = isStation(block) || (!air(event.getTo()) && isTopOfStation(block));
        if (!blocked) {
            return;
        }
        event.setCancelled(true);
        if (event.getEntity() instanceof FallingBlock falling && falling.getDropItem()) {
            var material = event.getTo();
            if (material.isItem()) {
                block.getWorld().dropItemNaturally(block.getLocation().add(0.5, 0.5, 0.5), ItemStack.of(material));
            }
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

    /** 미는 블록에 작업대가 있거나, 민 블록·피스톤 머리가 작업대 위 칸으로 들어가면 막는다. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        var facing = facing(event);
        if (moves(event.getBlocks(), facing) || isTopOfStation(event.getBlock().getRelative(facing))) {
            event.setCancelled(true);
        }
    }

    /** 당기는 블록에 작업대가 있거나, 당긴 블록이 작업대 위 칸으로 들어가면 막는다. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        if (moves(event.getBlocks(), facing(event).getOppositeFace())) {
            event.setCancelled(true);
        }
    }

    /** 블록들을 {@code direction}으로 한 칸 옮기면 작업대가 움직이거나 작업대 위 칸이 막힌다. */
    private boolean moves(List<Block> blocks, BlockFace direction) {
        return blocks.stream().anyMatch(b -> isStation(b) || isTopOfStation(b.getRelative(direction)));
    }

    /**
     * 피스톤이 향한 쪽. 당길 때 {@link BlockPistonEvent#getDirection()}이 움직이는 방향인지 향한 쪽인지가 구현마다 달라
     * 피스톤 블록 자체의 방향을 쓴다.
     */
    private static BlockFace facing(BlockPistonEvent event) {
        return event.getBlock().getBlockData() instanceof Directional directional
                ? directional.getFacing() : event.getDirection();
    }

    /** {@link Material#isAir()}와 같지만 서버 레지스트리를 쓰지 않는다 (단위 시험에서도 돈다). */
    private static boolean air(Material material) {
        return material == Material.AIR || material == Material.CAVE_AIR || material == Material.VOID_AIR;
    }

    private void refuse(Player player) {
        player.sendActionBar(messages.get("workbench.board.protected"));
    }

    private boolean isTopOfStation(Block block) {
        return isStation(block.getRelative(BlockFace.DOWN));
    }

    private boolean isStation(Block block) {
        return stationAt.test(WorkbenchConfig.blockKey(block.getWorld().getName(), block.getX(), block.getY(), block.getZ()));
    }
}
