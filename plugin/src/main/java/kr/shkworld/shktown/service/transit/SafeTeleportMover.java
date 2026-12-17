package kr.shkworld.shktown.service.transit;

import kr.shkworld.shktown.core.transit.SafeSpots;
import kr.shkworld.shktown.core.transit.Station;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * 도착 청크를 불러오고, 서 있어도 안전한 자리(발밑이 단단하고 발·머리 칸이 비어 있으며 위험 블록이 없는 곳)를 찾아
 * 순간이동한다 (TRANSIT-REQ-042 임시: 낙하·질식 방지). 안전한 자리가 없으면 이동하지 않는다. 모든 Bukkit 호출은 메인 스레드다.
 */
public final class SafeTeleportMover implements TripMover {
    public static final String PLAYER_OFFLINE = "player-offline";
    public static final String WORLD_MISSING = "world-missing";
    public static final String CHUNK_FAILED = "chunk-failed";
    public static final String NO_SAFE_SPOT = "no-safe-spot";
    public static final String TELEPORT_REFUSED = "teleport-refused";

    private final JavaPlugin plugin;

    public SafeTeleportMover(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    /** 도착 위치. 정류장({@link Station})과 경찰 시설 등 어느 쪽에서든 이 모양으로 넘긴다. */
    public record Target(String id, String world, double x, double y, double z, float yaw, float pitch) {}

    @Override
    public void move(Player player, Station to, int searchRange, Consumer<TripFareService.Move> done) {
        moveTo(player, new Target(to.id(), to.world(), to.x(), to.y(), to.z(), to.yaw(), to.pitch()),
                searchRange, done);
    }

    /** {@code to} 근처의 안전한 자리로 옮긴다. {@code done}은 메인 스레드에서 정확히 한 번 불린다. */
    public void moveTo(Player player, Target to, int searchRange, Consumer<TripFareService.Move> done) {
        var once = new Once(done);
        try {
            if (!player.isOnline()) {
                once.fail(PLAYER_OFFLINE);
                return;
            }
            var world = plugin.getServer().getWorld(to.world());
            if (world == null) {
                once.fail(WORLD_MISSING);
                return;
            }
            var chunkX = Math.floorDiv((int) Math.floor(to.x()), 16);
            var chunkZ = Math.floorDiv((int) Math.floor(to.z()), 16);
            world.getChunkAtAsync(chunkX, chunkZ, true).whenComplete((chunk, error) ->
                    plugin.getServer().getScheduler().runTask(plugin, () -> {
                        if (error != null || chunk == null) {
                            once.fail(CHUNK_FAILED);
                            return;
                        }
                        arrive(player, to, searchRange, new BukkitTerrain(world), world, once);
                    }));
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "교통 이동 준비 실패: " + to.id(), e);
            once.fail(CHUNK_FAILED);
        }
    }

    private void arrive(Player player, Target to, int range, BukkitTerrain terrain, org.bukkit.World world, Once once) {
        try {
            if (!player.isOnline()) {
                once.fail(PLAYER_OFFLINE);
                return;
            }
            var spot = SafeSpots.find(terrain, (int) Math.floor(to.x()), (int) Math.floor(to.y()),
                    (int) Math.floor(to.z()), range);
            if (spot.isEmpty()) {
                once.fail(NO_SAFE_SPOT);
                return;
            }
            var target = new Location(world, spot.get().x() + 0.5, spot.get().y(), spot.get().z() + 0.5, to.yaw(), to.pitch());
            player.teleportAsync(target).whenComplete((moved, error) ->
                    plugin.getServer().getScheduler().runTask(plugin, () -> {
                        if (error == null && Boolean.TRUE.equals(moved)) {
                            once.moved();
                        } else {
                            once.fail(TELEPORT_REFUSED);
                        }
                    }));
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "교통 이동 실패: " + to.id(), e);
            once.fail(TELEPORT_REFUSED);
        }
    }

    /** 결과를 한 번만 전한다. */
    private static final class Once {
        private final Consumer<TripFareService.Move> done;
        private boolean called;

        Once(Consumer<TripFareService.Move> done) {
            this.done = done;
        }

        void moved() {
            deliver(new TripFareService.Move.Moved());
        }

        void fail(String reason) {
            deliver(new TripFareService.Move.Failed(reason));
        }

        private void deliver(TripFareService.Move move) {
            if (called) {
                return;
            }
            called = true;
            done.accept(move);
        }
    }
}
