package kr.shkworld.shktown.service.transit;

import java.util.Optional;
import java.util.function.Supplier;
import kr.shkworld.shktown.core.transit.BusSchedule;
import kr.shkworld.shktown.core.transit.Station;
import kr.shkworld.shktown.core.transit.TaxiScene;
import kr.shkworld.shktown.core.transit.TransitConfig;
import kr.shkworld.shktown.core.transit.TransitMode;
import kr.shkworld.shktown.message.Messages;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/** 요금과 승차장 없이 택시 뒷좌석 연출만 보는 시험 운행 ({@code /shktransit cabin}). 한 번에 한 명만 타고, 끝나면 원래 자리로 돌아온다. */
public final class TaxiPreview implements Listener {
    private static final int RIDE_TICKS = 23 * 20;

    private final JavaPlugin plugin;
    private final Messages messages;
    private final Supplier<TransitConfig> config;
    private final TaxiScenes scenes;
    private final TransitReturns returns;
    private Trip trip;
    private BukkitTask task;

    private static final class Trip {
        final Player player;
        final TaxiScene scene;
        final boolean night;
        final Location origin;
        final Station from;
        final long boardAt;
        /** 도착할 틱. 앉으면 정한다. */
        long arriveAt;
        boolean moving;

        Trip(Player player, TaxiScene scene, boolean night, long boardAt) {
            this.player = player;
            this.scene = scene;
            this.night = night;
            this.origin = player.getLocation();
            this.from = new Station("taxi-preview", TransitMode.TAXI, "시험 운행", "", origin.getWorld().getName(), origin.getX(), origin.getY(),
                    origin.getZ(), origin.getYaw(), origin.getPitch(), Optional.empty());
            this.boardAt = boardAt;
        }
    }

    public TaxiPreview(JavaPlugin plugin, Messages messages, Supplier<TransitConfig> config, TaxiScenes scenes, TransitReturns returns) {
        this.plugin = plugin;
        this.messages = messages;
        this.config = config;
        this.scenes = scenes;
        this.returns = returns;
    }

    /** @return 시작하지 못한 이유. 시작했으면 비어 있다 */
    public Optional<String> start(Player player, boolean night) {
        if (trip != null) {
            return Optional.of("시험 운행은 한 번에 한 명만 할 수 있습니다: " + trip.player.getName());
        }
        var scene = config.get().taxi().scene();
        if (scene.isEmpty()) {
            return Optional.of("뒷좌석 연출이 꺼져 있거나 자리가 등록되지 않았습니다. transit.yml taxi.scene을 확인하고, 빈 하늘에서 /shkmap set taxi_scene_1 <사유>로 등록하세요.");
        }
        trip = new Trip(player, scene.get(), night, now() + scene.get().fade().ticks());
        scenes.darken(player, trip.scene);
        task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 1, 2);
        return Optional.empty();
    }

    private long now() {
        return plugin.getServer().getCurrentTick();
    }

    private void tick() {
        var current = trip;
        if (current.moving) {
            return;
        }
        if (current.arriveAt == 0) {
            if (now() >= current.boardAt) {
                returns.remember(current.player, current.from);
                board(current);
            }
        } else if (now() >= current.arriveAt) {
            finish(current, "시험 운행을 마쳤습니다.");
        } else if (!scenes.seated(current.player)) {
            finish(current, "좌석이나 모델이 사라져 시험 운행을 끝냅니다.");
        } else {
            if (current.arriveAt - now() <= current.scene.fade().ticks()) {
                scenes.darken(current.player, current.scene);
            }
            current.player.sendActionBar(messages.get("transit-use.taxi.riding", "station", current.from.name(), "seconds",
                    String.valueOf(BusSchedule.seconds(current.arriveAt - now()))));
        }
    }

    private void board(Trip current) {
        current.moving = true;
        scenes.board(current.player, current.scene.preview(), current.scene, current.night, moved -> {
            if (trip != current) {
                return; // 그사이 접속을 끊었다
            }
            current.moving = false;
            if (moved instanceof TripFareService.Move.Failed failed) {
                finish(current, "시험 운행을 시작하지 못했습니다: " + failed.reason());
            } else {
                current.arriveAt = now() + RIDE_TICKS;
            }
        });
    }

    /** 있던 자리 그대로 돌려보낸다. 공중에서 시작했을 수 있어 안전한 자리를 찾지 않는다. */
    private void finish(Trip current, String message) {
        clear();
        scenes.release(current.player);
        current.player.teleportAsync(current.origin).whenComplete((moved, error) -> plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (error == null && moved) {
                returns.forget(current.player);
                current.player.sendMessage(message);
            } else if (current.player.isOnline()) {
                returns.bringBack(current.player, current.from, "transit-use.taxi.returned");
            }
        }));
    }

    private void clear() {
        trip = null;
        if (task != null) {
            task.cancel();
            task = null;
        }
    }

    /** 돌아갈 자리는 남겨 두었으므로 다음 접속 때 그리로 보낸다. */
    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        if (trip != null && trip.player.equals(event.getPlayer())) {
            clear();
        }
    }
}
