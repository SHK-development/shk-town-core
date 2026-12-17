package kr.shkworld.shktown.service.transit;

import kr.shkworld.shktown.core.transit.Terrain;
import org.bukkit.Material;
import org.bukkit.World;

import java.util.Set;

/**
 * 불러온 청크의 블록을 {@link Terrain} 판정으로 바꾼다 (메인 스레드). 청크가 불러와져 있어야 한다.
 * 액체·불·가시·거미줄 등 서 있으면 다치거나 갇히는 칸은 HAZARD, 통과할 수 있는 칸은 PASSABLE, 그 외 충돌 블록은 SOLID다.
 */
final class BukkitTerrain implements Terrain {
    private static final Set<Material> HAZARDS = Set.of(
            Material.FIRE, Material.SOUL_FIRE, Material.LAVA, Material.WATER, Material.BUBBLE_COLUMN,
            Material.CACTUS, Material.MAGMA_BLOCK, Material.CAMPFIRE, Material.SOUL_CAMPFIRE,
            Material.SWEET_BERRY_BUSH, Material.WITHER_ROSE, Material.COBWEB, Material.POWDER_SNOW,
            Material.POINTED_DRIPSTONE, Material.END_PORTAL, Material.NETHER_PORTAL, Material.END_GATEWAY);

    private final World world;

    BukkitTerrain(World world) {
        this.world = world;
    }

    @Override
    public Cell cell(int x, int y, int z) {
        if (y < world.getMinHeight() || y >= world.getMaxHeight()) {
            return Cell.HAZARD;
        }
        var block = world.getBlockAt(x, y, z);
        var type = block.getType();
        if (HAZARDS.contains(type) || block.isLiquid()) {
            return Cell.HAZARD;
        }
        return block.isPassable() ? Cell.PASSABLE : Cell.SOLID;
    }
}
