package kr.shkworld.shktown.listener.living;

import kr.shkworld.shktown.core.living.farming.FarmingRules;
import kr.shkworld.shktown.core.living.farming.FarmingRules.Plot;
import kr.shkworld.shktown.core.living.farming.PlotFinder;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * 농사 구역의 블록을 읽어 지어진 밭을 찾는다. 맵은 바꾸지 않는다. 청크는 비동기로 하나씩 불러오고, 한 틱에 {@link #BUDGET_NANOS}만큼만
 * 읽어 서버가 멈추지 않게 한다. 메인 스레드에서 시작하고 결과도 메인 스레드에서 받는다.
 */
public final class PlotScan {
    private static final long BUDGET_NANOS = 5_000_000;

    /** @param blocked 빠진 밭마다 다른 블록이 있는 칸 (좌표와 블록 이름) */
    public record Found(PlotFinder.Result result, Map<PlotFinder.At, String> blocked) {}

    private final JavaPlugin plugin;
    private final World world;
    private final FarmingRules rules;
    private final Collection<String> reserved;
    private final Map<PlotFinder.At, PlotFinder.Cell> cells = new HashMap<>();
    private final CompletableFuture<Found> done = new CompletableFuture<>();
    private final List<int[]> chunks = new ArrayList<>();
    private int nextChunk;

    private PlotScan(JavaPlugin plugin, World world, FarmingRules rules, Collection<String> reserved) {
        this.plugin = plugin;
        this.world = world;
        this.rules = rules;
        this.reserved = reserved;
        var zone = rules.zone();
        for (int x = zone.minX() >> 4; x <= zone.maxX() >> 4; x++) {
            for (int z = zone.minZ() >> 4; z <= zone.maxZ() >> 4; z++) {
                chunks.add(new int[] {x, z});
            }
        }
    }

    /**
     * @param rules    농사 구역이 있는 규칙
     * @param reserved 새 밭에 붙이지 않을 ID
     */
    public static CompletableFuture<Found> run(JavaPlugin plugin, World world, FarmingRules rules,
                                               Collection<String> reserved) {
        var scan = new PlotScan(plugin, world, rules, reserved);
        scan.load();
        return scan.done;
    }

    private void load() {
        if (nextChunk == chunks.size()) {
            finish();
            return;
        }
        var at = chunks.get(nextChunk++);
        world.getChunkAtAsync(at[0], at[1], false).whenComplete((chunk, error) -> guarded(() -> {
            if (error != null) {
                throw new IllegalStateException("청크를 읽지 못했습니다: " + at[0] + ", " + at[1], error);
            }
            if (chunk == null) {
                load(); // 아직 만들어지지 않은 곳에는 밭이 없다
                return;
            }
            chunk.addPluginChunkTicket(plugin);
            read(chunk, 0);
        }));
    }

    /** 세로 줄 하나씩 읽고, 이번 틱의 몫을 다 쓰면 다음 틱에 이어서 읽는다. */
    private void read(Chunk chunk, int column) {
        var zone = rules.zone();
        long until = System.nanoTime() + BUDGET_NANOS;
        for (int i = column; i < 256; i++) {
            if (System.nanoTime() > until) {
                int from = i;
                plugin.getServer().getScheduler().runTask(plugin, () -> guarded(() -> read(chunk, from)));
                return;
            }
            int x = (chunk.getX() << 4) + (i & 15);
            int z = (chunk.getZ() << 4) + (i >> 4);
            if (x < zone.minX() || x > zone.maxX() || z < zone.minZ() || z > zone.maxZ()) {
                continue;
            }
            for (int y = Math.max(zone.minY(), world.getMinHeight()); y <= Math.min(zone.maxY(), world.getMaxHeight() - 1); y++) {
                var cell = PlotGround.cell(world.getBlockAt(x, y, z), rules);
                if (cell != null) {
                    cells.put(new PlotFinder.At(x, y, z), cell);
                }
            }
        }
        chunk.removePluginChunkTicket(plugin);
        // 불러온 청크가 이어지면 콜백이 바로 불린다. 다음 틱으로 넘겨 한 틱의 몫을 지킨다.
        plugin.getServer().getScheduler().runTask(plugin, () -> guarded(this::load));
    }

    /** 읽은 칸만으로 하는 계산이라 메인 스레드 밖에서 한다. */
    private void finish() {
        var scheduler = plugin.getServer().getScheduler();
        scheduler.runTaskAsynchronously(plugin, () -> guarded(() -> {
            var result = PlotFinder.find(cells, rules.zone(), rules.plots(), reserved);
            scheduler.runTask(plugin, () -> guarded(() -> describe(result)));
        }));
    }

    private void describe(PlotFinder.Result result) {
        var blocked = new HashMap<PlotFinder.At, String>();
        var checks = result.near().stream().map(at -> {
            var plot = new Plot("", world.getName(), at.x(), at.y(), at.z());
            return PlotGround.load(world, plot).thenRun(() -> blocked.put(at,
                    PlotGround.describe(PlotGround.blocked(world, plot, rules))));
        }).toArray(CompletableFuture[]::new);
        CompletableFuture.allOf(checks).whenComplete((ignored, error) -> {
            if (error != null) {
                done.completeExceptionally(error);
            } else {
                done.complete(new Found(result, Map.copyOf(blocked)));
            }
        });
    }

    private void guarded(Runnable step) {
        try {
            step.run();
        } catch (RuntimeException | LinkageError error) {
            done.completeExceptionally(error);
        }
    }
}
