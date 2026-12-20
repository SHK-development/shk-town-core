package kr.shkworld.shktown.listener.workbench;

import kr.shkworld.shktown.config.workbench.WorkbenchConfig;
import kr.shkworld.shktown.message.Messages;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.entity.Enderman;
import org.bukkit.entity.Entity;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.ExplosionResult;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 작업대 블록 보호: 작업대 자체와 바로 위 칸을 플레이어·엔티티·폭발·피스톤으로부터 지킨다 (QA L2 권고 2026-12-21). */
class WorkbenchBlockGuardTest {
    private static final World WORLD = fake(World.class, "World[w]", (name, args) -> name.equals("getName") ? "w" : null);
    /** 작업대 한 대: (0,64,0). 위 칸은 (0,65,0). */
    private static final Set<String> STATIONS = Set.of(WorkbenchConfig.blockKey("w", 0, 64, 0));

    private final WorkbenchBlockGuard guard = new WorkbenchBlockGuard(STATIONS::contains, Messages.defaults());

    @Test
    void onlyAdminsBreakAStation() {
        var user = new FakePlayer(false);
        var event = new BlockBreakEvent(block(0, 64, 0), user.proxy);
        guard.onBreak(event);
        assertTrue(event.isCancelled());
        assertEquals(1, user.actionBars.size());

        var admin = new FakePlayer(true);
        var byAdmin = new BlockBreakEvent(block(0, 64, 0), admin.proxy);
        guard.onBreak(byAdmin);
        assertFalse(byAdmin.isCancelled());

        var other = new BlockBreakEvent(block(1, 64, 0), user.proxy);
        guard.onBreak(other);
        assertFalse(other.isCancelled());
    }

    @Test
    void placingOnTheTopCellIsRefusedExceptForAdmins() {
        var onTop = place(block(0, 65, 0), new FakePlayer(false));
        guard.onPlace(onTop);
        assertTrue(onTop.isCancelled());

        var beside = place(block(1, 65, 0), new FakePlayer(false));
        guard.onPlace(beside);
        assertFalse(beside.isCancelled());

        var byAdmin = place(block(0, 65, 0), new FakePlayer(true));
        guard.onPlace(byAdmin);
        assertFalse(byAdmin.isCancelled());
    }

    @Test
    void theUpperHalfOfATwoBlockPlaceAlsoCounts() {
        // 2칸 블록의 첫 칸은 옆 (1,65,0), 둘째 칸이 작업대 위 칸 (0,65,0)에 걸친다
        var states = List.of(state(block(1, 65, 0)), state(block(0, 65, 0)));
        var player = new FakePlayer(false);
        var event = new BlockMultiPlaceEvent(states, block(1, 64, 0), null, player.proxy, true, EquipmentSlot.HAND);
        guard.onPlace(event);
        assertTrue(event.isCancelled());
    }

    @Test
    void fallingBlocksAndEndermenCannotFillTheTopCellOrTakeTheStation() {
        var landing = new EntityChangeBlockEvent(fallingBlock(), block(0, 65, 0), data(Material.SAND));
        guard.onEntityChangeBlock(landing);
        assertTrue(landing.isCancelled());

        var elsewhere = new EntityChangeBlockEvent(fallingBlock(), block(2, 65, 0), data(Material.SAND));
        guard.onEntityChangeBlock(elsewhere);
        assertFalse(elsewhere.isCancelled());

        var enderman = fake(Enderman.class, "Enderman", (name, args) -> null);
        var pickUp = new EntityChangeBlockEvent(enderman, block(0, 64, 0), data(Material.AIR));
        guard.onEntityChangeBlock(pickUp);
        assertTrue(pickUp.isCancelled());

        // 위 칸에 있던 것이 사라지는 것(예: 떨어지기 시작)은 막지 않는다
        var leaving = new EntityChangeBlockEvent(fallingBlock(), block(0, 65, 0), data(Material.AIR));
        guard.onEntityChangeBlock(leaving);
        assertFalse(leaving.isCancelled());
    }

    @Test
    void explosionsSkipTheStationButKeepOtherBlocks() {
        var entityBlast = new EntityExplodeEvent(fake(Entity.class, "Creeper", (n, a) -> null),
                new Location(WORLD, 0, 64, 0), new ArrayList<>(List.of(block(0, 64, 0), block(1, 64, 0))),
                1f, ExplosionResult.DESTROY);
        guard.onEntityExplode(entityBlast);
        assertEquals(List.of(key(1, 64, 0)), keys(entityBlast.blockList()));

        var blockBlast = new BlockExplodeEvent(block(2, 64, 0), state(block(2, 64, 0)),
                new ArrayList<>(List.of(block(0, 64, 0), block(0, 65, 0))), 1f, ExplosionResult.DESTROY);
        guard.onBlockExplode(blockBlast);
        assertEquals(List.of(key(0, 65, 0)), keys(blockBlast.blockList()));
    }

    @Test
    void pistonsCannotPushTheStationNorPushIntoTheTopCell() {
        var pushStation = new BlockPistonExtendEvent(piston(-2, 64, 0, BlockFace.EAST), List.of(block(-1, 64, 0), block(0, 64, 0)), BlockFace.EAST);
        guard.onPistonExtend(pushStation);
        assertTrue(pushStation.isCancelled());

        var pushIntoTop = new BlockPistonExtendEvent(piston(-2, 65, 0, BlockFace.EAST), List.of(block(-1, 65, 0)), BlockFace.EAST);
        guard.onPistonExtend(pushIntoTop);
        assertTrue(pushIntoTop.isCancelled());

        var pushDown = new BlockPistonExtendEvent(piston(0, 67, 0, BlockFace.DOWN), List.of(block(0, 66, 0)), BlockFace.DOWN);
        guard.onPistonExtend(pushDown);
        assertTrue(pushDown.isCancelled());

        var headIntoTop = new BlockPistonExtendEvent(piston(-1, 65, 0, BlockFace.EAST), List.of(), BlockFace.EAST);
        guard.onPistonExtend(headIntoTop);
        assertTrue(headIntoTop.isCancelled());

        var unrelated = new BlockPistonExtendEvent(piston(-2, 70, 0, BlockFace.EAST), List.of(block(-1, 70, 0)), BlockFace.EAST);
        guard.onPistonExtend(unrelated);
        assertFalse(unrelated.isCancelled());
    }

    @Test
    void stickyPistonsCannotPullIntoTheTopCellWhateverDirectionTheEventReports() {
        // 피스톤 (-1,65,0)이 동쪽을 보고 (1,65,0)을 당기면 서쪽으로 한 칸, 작업대 위 칸 (0,65,0)에 들어온다
        for (var reported : List.of(BlockFace.EAST, BlockFace.WEST)) {
            var pull = new BlockPistonRetractEvent(piston(-1, 65, 0, BlockFace.EAST), List.of(block(1, 65, 0)), reported);
            guard.onPistonRetract(pull);
            assertTrue(pull.isCancelled(), "reported " + reported);
        }

        var pullAway = new BlockPistonRetractEvent(piston(3, 65, 0, BlockFace.EAST), List.of(block(5, 65, 0)), BlockFace.EAST);
        guard.onPistonRetract(pullAway);
        assertFalse(pullAway.isCancelled());

        var pullStation = new BlockPistonRetractEvent(piston(-2, 64, 0, BlockFace.EAST), List.of(block(0, 64, 0)), BlockFace.EAST);
        guard.onPistonRetract(pullStation);
        assertTrue(pullStation.isCancelled());
    }

    // --- 가짜 객체 ---

    private interface Answer {
        Object answer(String method, Object[] args);
    }

    @SuppressWarnings("unchecked")
    private static <T> T fake(Class<T> type, String label, Answer answer) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> switch (method.getName()) {
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            case "toString" -> label;
            default -> answer.answer(method.getName(), args);
        });
    }

    private static Block block(int x, int y, int z) {
        return block(x, y, z, data(Material.STONE));
    }

    private static Block block(int x, int y, int z, BlockData data) {
        return fake(Block.class, "Block[" + x + "," + y + "," + z + "]", (name, args) -> switch (name) {
            case "getWorld" -> WORLD;
            case "getX" -> x;
            case "getY" -> y;
            case "getZ" -> z;
            case "getBlockData" -> data;
            case "getRelative" -> relative(x, y, z, args);
            default -> throw new UnsupportedOperationException(name);
        });
    }

    private static Block relative(int x, int y, int z, Object[] args) {
        if (args[0] instanceof BlockFace face) {
            int distance = args.length > 1 ? (int) args[1] : 1;
            return block(x + face.getModX() * distance, y + face.getModY() * distance, z + face.getModZ() * distance);
        }
        return block(x + (int) args[0], y + (int) args[1], z + (int) args[2]);
    }

    private static Block piston(int x, int y, int z, BlockFace facing) {
        var data = fake(Directional.class, "Piston[" + facing + "]", (name, args) -> switch (name) {
            case "getFacing" -> facing;
            case "getMaterial" -> Material.STICKY_PISTON;
            default -> throw new UnsupportedOperationException(name);
        });
        return block(x, y, z, data);
    }

    private static BlockData data(Material material) {
        return fake(BlockData.class, "Data[" + material + "]", (name, args) -> switch (name) {
            case "getMaterial" -> material;
            default -> throw new UnsupportedOperationException(name);
        });
    }

    private static BlockState state(Block block) {
        return fake(BlockState.class, "State[" + block + "]", (name, args) -> switch (name) {
            case "getBlock" -> block;
            default -> throw new UnsupportedOperationException(name);
        });
    }

    private static FallingBlock fallingBlock() {
        return fake(FallingBlock.class, "FallingBlock", (name, args) -> switch (name) {
            case "getDropItem" -> false; // 아이템으로 떨어뜨리기는 서버(ItemStack)가 있어야 해 런타임 시험에서 본다
            default -> throw new UnsupportedOperationException(name);
        });
    }

    private static BlockPlaceEvent place(Block placed, FakePlayer player) {
        return new BlockPlaceEvent(placed, state(placed), placed.getRelative(BlockFace.DOWN), null, player.proxy, true, EquipmentSlot.HAND);
    }

    private static String key(int x, int y, int z) {
        return WorkbenchConfig.blockKey("w", x, y, z);
    }

    private static List<String> keys(List<Block> blocks) {
        return blocks.stream().map(b -> key(b.getX(), b.getY(), b.getZ())).toList();
    }

    private static final class FakePlayer {
        final List<Object> actionBars = new ArrayList<>();
        final Player proxy;

        FakePlayer(boolean admin) {
            proxy = fake(Player.class, "Player[admin=" + admin + "]", (name, args) -> switch (name) {
                case "hasPermission" -> admin;
                case "sendActionBar" -> {
                    actionBars.add(args[0]);
                    yield null;
                }
                default -> throw new UnsupportedOperationException(name);
            });
        }
    }
}
