package kr.shkworld.shktown.listener.living;

import kr.shkworld.shktown.core.living.farming.FarmingRules;
import kr.shkworld.shktown.core.living.farming.FarmingRules.Plot;
import kr.shkworld.shktown.core.living.farming.PlotFinder;
import net.momirealms.craftengine.bukkit.api.CraftEngineBlocks;
import net.momirealms.craftengine.core.util.Key;
import net.momirealms.customcrops.api.BukkitCustomCropsPlugin;
import net.momirealms.customcrops.api.core.BuiltInBlockMechanics;
import net.momirealms.customcrops.api.core.block.PotBlock;
import net.momirealms.customcrops.api.core.world.Pos3;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.Waterlogged;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * 농지 바닥 25칸을 검사하고, 플레이어가 농지를 등록할 때만 화분과 가운데 물을 놓는다 (개발자 2026-12-23: 맵에 이미 있는 것을 덮어쓰지
 * 않는다). 바꾸는 블록은 설정 {@code farming.yml pot-soil}의 흙과, 가운데 칸의 우리 화분뿐이다. 메인 스레드에서만 쓴다.
 */
final class PlotGround {
    /** 항상 물이 담긴 모습의 화분 (FARMING-DEC-005: 실제 수분과 외형 분리, CustomCrops pots/default.yml의 dry·wet도 같은 모델). */
    private static final String POT = "customcrops:wet_pot";
    private static final Set<String> POTS = Set.of(POT, "customcrops:dry_pot");
    /** 경고 한 줄에 적는 최대 칸 수. */
    private static final int LISTED = 5;

    private PlotGround() {}

    /** 농지로 쓸 수 없는 바닥 칸. */
    record Cell(int x, int y, int z, String block) {
        @Override
        public String toString() {
            return x + "," + y + "," + z + "(" + block + ")";
        }
    }

    /** 등록할 수 없게 하는 칸: 흙도 우리 화분도 아닌 칸. 가운데 칸은 물이어도 된다. 비어 있으면 등록할 수 있다. */
    static List<Cell> blocked(World world, Plot plot, FarmingRules rules) {
        return cells(world, plot, (block, center) -> replaceable(block, rules) || POTS.contains(id(block))
                || center && isWater(block));
    }

    /** 이미 등록된 농지에서 심을 수 없는 칸: 우리 화분이 아닌 칸. 가운데 칸은 물이나 화분이면 된다. */
    static List<Cell> unplantable(World world, Plot plot) {
        return cells(world, plot, (block, center) -> POTS.contains(id(block)) || center && isWater(block));
    }

    /** 밭 찾기용: 이 칸을 농지 바닥으로 쓸 수 있으면 그 종류, 아니면 null. {@link #blocked}와 같은 기준이다. */
    static PlotFinder.Cell cell(Block block, FarmingRules rules) {
        if (block.getType().isAir()) {
            return null;
        }
        var id = id(block);
        return POTS.contains(id) || rules.potSoil().contains(id) ? PlotFinder.Cell.SOIL
                : isWater(block) ? PlotFinder.Cell.WATER : null;
    }

    /** 밭이 걸친 청크를 비동기로 불러온다. 뒤따르는 작업은 메인 스레드에서 이어진다. */
    static CompletableFuture<Void> load(World world, Plot plot) {
        int end = FarmingRules.PLOT_SIZE - 1;
        var chunks = new ArrayList<CompletableFuture<?>>();
        for (int x = plot.x() >> 4; x <= plot.x() + end >> 4; x++) {
            for (int z = plot.z() >> 4; z <= plot.z() + end >> 4; z++) {
                chunks.add(world.getChunkAtAsync(x, z));
            }
        }
        return CompletableFuture.allOf(chunks.toArray(CompletableFuture[]::new));
    }

    static String describe(List<Cell> cells) {
        String listed = cells.stream().limit(LISTED).map(Cell::toString).collect(Collectors.joining(" "));
        return cells.size() + "칸 " + listed + (cells.size() > LISTED ? " …" : "");
    }

    /**
     * 흙인 칸에 화분을, 가운데 칸에 물을 놓는다. 그 밖의 칸은 그대로 둔다. CustomCrops 화분 상태가 없으면 만들어 둔다
     * (물주기 없이 바로 심을 수 있도록). 물은 화분 배치가 실패해도 놓이게 먼저 둔다.
     */
    static void prepare(World world, Plot plot, FarmingRules rules) {
        var customCrops = BukkitCustomCropsPlugin.getInstance().getWorldManager().getWorld(world);
        var potBlock = (PotBlock) BuiltInBlockMechanics.POT.mechanic();
        placeWater(world, plot, rules);
        for (int x = plot.x(); x < plot.x() + FarmingRules.PLOT_SIZE; x++) {
            for (int z = plot.z(); z < plot.z() + FarmingRules.PLOT_SIZE; z++) {
                if (plot.waterColumn(x, z)) {
                    continue;
                }
                var block = world.getBlockAt(x, plot.y(), z);
                if (replaceable(block, rules)) {
                    CraftEngineBlocks.place(block.getLocation(), Key.of(POT), false);
                }
                if (!POTS.contains(id(block))) {
                    continue;
                }
                var pos = new Pos3(x, plot.y(), z);
                customCrops.filter(w -> w.getBlockState(pos).isEmpty()).ifPresent(w -> {
                    // 화분 ID가 아니라 블록 ID를 받는다. 그 블록을 쓰는 화분 설정이 없으면 null이다.
                    var state = potBlock.createBlockState(POT);
                    if (state != null) {
                        w.addBlockState(pos, state);
                    }
                });
            }
        }
    }

    /**
     * 가운데 칸이 흙이나 우리 화분이면 물로 바꾼다 (개발자 2026-12-22: 5×5 밭, 가운데 물). 모양만이고 성장에는 영향이 없다 (DEC-005).
     * 그 위에 CraftEngine 블록(작물 등)이 있으면 바꾸지 않는다.
     */
    private static void placeWater(World world, Plot plot, FarmingRules rules) {
        int x = plot.x() + FarmingRules.PLOT_SIZE / 2;
        int z = plot.z() + FarmingRules.PLOT_SIZE / 2;
        var block = world.getBlockAt(x, plot.y(), z);
        if (!replaceable(block, rules) && !POTS.contains(id(block))
                || CraftEngineBlocks.isCustomBlock(block.getRelative(0, 1, 0))) {
            return;
        }
        BukkitCustomCropsPlugin.getInstance().getWorldManager().getWorld(world)
                .ifPresent(w -> w.removeBlockState(new Pos3(x, plot.y(), z)));
        if (CraftEngineBlocks.isCustomBlock(block)) {
            CraftEngineBlocks.remove(block);
        }
        block.setType(Material.WATER);
    }

    @FunctionalInterface
    private interface Usable {
        boolean test(Block block, boolean center);
    }

    private static List<Cell> cells(World world, Plot plot, Usable usable) {
        var found = new ArrayList<Cell>();
        for (int x = plot.x(); x < plot.x() + FarmingRules.PLOT_SIZE; x++) {
            for (int z = plot.z(); z < plot.z() + FarmingRules.PLOT_SIZE; z++) {
                var block = world.getBlockAt(x, plot.y(), z);
                if (!usable.test(block, plot.waterColumn(x, z))) {
                    found.add(new Cell(x, plot.y(), z, id(block)));
                }
            }
        }
        return found;
    }

    private static boolean replaceable(Block block, FarmingRules rules) {
        return rules.potSoil().contains(id(block));
    }

    private static boolean isWater(Block block) {
        return block.getType() == Material.WATER || block.getBlockData() instanceof Waterlogged logged && logged.isWaterlogged();
    }

    /** CraftEngine 블록은 그 ID({@code customcrops:wet_pot}), 바닐라 블록은 종류 이름({@code FARMLAND}). */
    static String id(Block block) {
        return CraftEngineBlocks.isCustomBlock(block)
                ? BukkitCustomCropsPlugin.getInstance().getItemManager().blockID(block) : block.getType().name();
    }
}
