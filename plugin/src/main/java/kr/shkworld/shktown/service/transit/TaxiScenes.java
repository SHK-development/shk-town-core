package kr.shkworld.shktown.service.transit;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Level;
import kr.shkworld.shktown.core.transit.Station;
import kr.shkworld.shktown.core.transit.TaxiScene;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.title.Title;
import org.bukkit.Location;
import org.bukkit.WeatherType;
import org.bukkit.World;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDismountEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/**
 * 택시 뒷좌석 연출({@link TaxiScene}): 빈 하늘의 좌석에 앉히고 그 승객에게만 차 안과 거리, 먼 풍경을 보여 준다. 엔티티는 모두 기준점에
 * 두고 변환으로만 옮기므로 추적 거리에 걸리지 않으며, 월드에 저장하지 않는다. 언제 태우고 내릴지는 부른 쪽이 정한다.
 */
public final class TaxiScenes implements Listener {
    static final String SEAT_REFUSED = "seat-refused";
    /** 좌석 엔티티에서 앉은 사람의 눈까지의 높이: 몸이 좌석보다 0.6 낮고 눈높이는 1.62다. */
    private static final double SEAT_TO_EYE = 1.02;
    /** 모델이 승객에게 전달됐는지 알 수 없어도 이만큼(틱) 지나면 화면을 밝힌다. */
    private static final int READY_LIMIT = 60;
    /** 어두워진 화면을 붙잡아 두는 시간. 옮긴 뒤 밝히므로 실제로는 이보다 먼저 끝난다. */
    private static final Duration HOLD = Duration.ofSeconds(15);
    private static final Duration TICK = Duration.ofMillis(50);

    private final JavaPlugin plugin;
    private final Map<UUID, Scene> scenes = new HashMap<>();
    private final Map<UUID, TaxiScene.Fade> dark = new HashMap<>();
    private final Set<String> missingItems = new HashSet<>();
    private BukkitTask task;

    /** 거리와 옆 차로의 차의 조각. {@code endsAt}은 뒤쪽 끝에 닿는 틱이다. */
    private static final class Piece {
        final ItemDisplay display;
        final TaxiScene.Flow flow;
        final double start;
        double endsAt;
        /** 앞으로 되돌려 놓았고 아직 움직이기 전이다. */
        boolean waiting;

        Piece(ItemDisplay display, TaxiScene.Flow flow, double start) {
            this.display = display;
            this.flow = flow;
            this.start = start;
        }
    }

    /** 승객에게만 보이는 날씨와 시각. 칸은 실제 하늘 아래에 있어 비가 차 안에 내리고, 시각이 모델의 낮밤과 다를 수 있다. */
    private record Sky(WeatherType weather, long time, boolean relative) {
        private static final long NOON = 6_000;
        private static final long MIDNIGHT = 18_000;

        /** 맑게 바꾸고 모델의 낮밤에 맞춘다. 바꾸기 전 모습을 돌려준다. */
        static Sky clear(Player player, TaxiScene.Night rules, boolean night) {
            var before = new Sky(player.getPlayerWeather(), player.getPlayerTimeOffset(), player.isPlayerTimeRelative());
            player.setPlayerWeather(WeatherType.CLEAR);
            if (rules.at(player.getPlayerTime() % 24_000) != night) {
                player.setPlayerTime(night ? MIDNIGHT : NOON, false);
            }
            return before;
        }

        void restore(Player player) {
            if (weather == null) {
                player.resetPlayerWeather();
            } else {
                player.setPlayerWeather(weather);
            }
            player.setPlayerTime(time, relative);
        }
    }

    private static final class Scene {
        final Player player;
        final TaxiScene rules;
        final Entity seat;
        final List<Entity> entities;
        final List<Piece> street;
        final long madeAt;
        final Sky before;
        /** 승객에게 모델이 전달되어 거리가 흐르기 시작했다. */
        boolean running;
        /** 이용이 끝났다. 다른 곳으로 옮겨져 자리를 뜨면 정리한다. */
        boolean released;
        /** 다른 곳으로 옮겨지는 중이라 자리에서 일어나도 된다. */
        boolean leaving;

        Scene(Player player, TaxiScene rules, Entity seat, List<Entity> entities, List<Piece> street, long madeAt, Sky before) {
            this.player = player;
            this.rules = rules;
            this.seat = seat;
            this.entities = entities;
            this.street = street;
            this.madeAt = madeAt;
            this.before = before;
        }

        boolean seated() {
            return seat.equals(player.getVehicle()) && entities.stream().allMatch(Entity::isValid);
        }
    }

    public TaxiScenes(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    private long now() {
        return plugin.getServer().getCurrentTick();
    }

    // --- 어두운 화면 ---

    /** 화면을 서서히 어둡게 한다. 이미 어두우면 그대로 둔다. */
    void darken(Player player, TaxiScene rules) {
        if (rules.fade().on() && dark.putIfAbsent(player.getUniqueId(), rules.fade()) == null) {
            show(player, rules.fade(), TICK.multipliedBy(rules.fade().ticks()), HOLD, Duration.ZERO);
        }
    }

    private void lighten(Player player) {
        var fade = dark.remove(player.getUniqueId());
        if (fade != null) {
            show(player, fade, Duration.ZERO, TICK.multipliedBy(2), TICK.multipliedBy(fade.ticks()));
        }
    }

    private static void show(Player player, TaxiScene.Fade fade, Duration in, Duration stay, Duration out) {
        player.showTitle(Title.title(MiniMessage.miniMessage().deserialize(fade.text()), Component.empty(), Title.Times.times(in, stay, out)));
    }

    // --- 타고 내리기 ---

    /** 칸으로 옮겨 앉힌다. 이미 연출 중이면 새로 만든다. {@code done}은 메인 스레드에서 한 번 불린다. */
    void board(Player player, Station cell, TaxiScene rules, boolean night, Consumer<TripFareService.Move> done) {
        close(player);
        var world = plugin.getServer().getWorld(cell.world());
        if (world == null) {
            done.accept(new TripFareService.Move.Failed(SafeTeleportMover.WORLD_MISSING));
            return;
        }
        var base = new Location(world, cell.x(), cell.y(), cell.z(), cell.yaw(), 0);
        var seat = seat(base, rules.eye());
        world.getChunkAtAsync(seat).thenCompose(chunk -> player.teleportAsync(seat)).whenComplete((moved, error) ->
                plugin.getServer().getScheduler().runTask(plugin, () -> done.accept(error == null && moved
                        ? sit(player, base, seat, rules, night) : failed(player, SafeTeleportMover.TELEPORT_REFUSED, error))));
    }

    /** 눈이 {@code eye}에 오는 좌석의 자리. yaw 0은 +z를 보며 그때 오른쪽은 -x다. */
    private static Location seat(Location base, TaxiScene.Eye eye) {
        double yaw = Math.toRadians(base.getYaw());
        return base.clone().add(-Math.cos(yaw) * eye.right() - Math.sin(yaw) * eye.forward(), eye.up() - SEAT_TO_EYE,
                -Math.sin(yaw) * eye.right() + Math.cos(yaw) * eye.forward());
    }

    private TripFareService.Move sit(Player player, Location base, Location at, TaxiScene rules, boolean night) {
        if (!player.isOnline()) {
            return new TripFareService.Move.Failed(SafeTeleportMover.PLAYER_OFFLINE);
        }
        var entities = new ArrayList<Entity>();
        try {
            var seat = spawn(player, at, display -> { });
            entities.add(seat);
            var suffix = night ? rules.night().suffix() : "";
            model(player, base, rules, rules.cabin(), suffix, 0, entities);
            model(player, base, rules, rules.sky(), suffix, 0, entities);
            var street = new ArrayList<Piece>();
            for (var flow : rules.flows()) {
                for (int i = 0; i < rules.street().count(); i++) {
                    double start = rules.start(i);
                    var display = model(player, base, rules, flow.part(), suffix, start, entities);
                    if (display != null) {
                        street.add(new Piece(display, flow, start));
                    }
                }
            }
            if (!seat.addPassenger(player)) {
                entities.forEach(Entity::remove);
                return new TripFareService.Move.Failed(SEAT_REFUSED);
            }
            scenes.put(player.getUniqueId(), new Scene(player, rules, seat, List.copyOf(entities), List.copyOf(street), now(),
                    Sky.clear(player, rules.night(), night)));
        } catch (RuntimeException e) {
            entities.forEach(Entity::remove);
            return failed(player, SEAT_REFUSED, e);
        }
        if (task == null) {
            task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 1, 1);
        }
        return new TripFareService.Move.Moved();
    }

    private TripFareService.Move failed(Player player, String reason, Throwable error) {
        if (error != null) {
            plugin.getLogger().log(Level.WARNING, "[교통] 택시 뒷좌석에 앉히지 못했습니다: " + player.getName(), error);
        }
        return new TripFareService.Move.Failed(reason);
    }

    /** 모델을 놓는다. 아이템이 없으면 한 번 알리고 그 모델만 뺀다. */
    private ItemDisplay model(Player player, Location base, TaxiScene rules, TaxiScene.Part part, String suffix, double forward,
                              List<Entity> entities) {
        var id = part.item() + suffix;
        var item = TransitItems.find(id);
        if (item.isEmpty()) {
            if (missingItems.add(id)) {
                plugin.getLogger().warning("[교통] 택시 뒷좌석 연출의 아이템 " + id + "이(가) 없어 빼고 보여 줍니다.");
            }
            return null;
        }
        var made = spawn(player, base, display -> {
            display.setItemStack(item.get());
            display.setBrightness(new Display.Brightness(rules.brightness(), rules.brightness()));
            display.setTransformation(placed(rules, part, forward));
        });
        entities.add(made);
        return made;
    }

    private ItemDisplay spawn(Player player, Location at, Consumer<ItemDisplay> look) {
        World world = at.getWorld();
        var made = world.spawn(at, ItemDisplay.class, display -> {
            display.setPersistent(false);
            display.setVisibleByDefault(false);
            look.accept(display);
        });
        player.showEntity(plugin, made);
        return made;
    }

    private static Transformation placed(TaxiScene rules, TaxiScene.Part part, double forward) {
        return new Transformation(new Vector3f(0, (float) part.up(), (float) (part.forward() + forward)),
                new AxisAngle4f((float) Math.toRadians(rules.turn()), 0, 1, 0),
                new Vector3f(part.scale(), part.scale(), part.scale()), new AxisAngle4f());
    }

    /** 좌석에 앉아 있고 모델도 모두 남아 있는가. */
    boolean seated(Player player) {
        var scene = scenes.get(player.getUniqueId());
        return scene != null && scene.seated();
    }

    /** 이용이 끝났다. 앉은 채로 두었다가 다른 곳으로 옮겨지면 정리하고 화면을 밝힌다. 그래서 옮기는 동안 떨어지지 않는다. */
    void release(Player player) {
        var scene = scenes.get(player.getUniqueId());
        if (scene != null) {
            scene.released = true;
        } else if (dark.remove(player.getUniqueId()) != null) {
            player.clearTitle(); // 타기 전에 취소했다
        }
    }

    private void close(Player player) {
        var scene = scenes.remove(player.getUniqueId());
        if (scene != null) {
            scene.entities.forEach(Entity::remove);
            scene.before.restore(player);
        }
    }

    // --- 진행 ---

    private void tick() {
        long now = now();
        for (var scene : List.copyOf(scenes.values())) {
            if (scene.released && !scene.seat.equals(scene.player.getVehicle())) {
                close(scene.player);
                lighten(scene.player);
            } else if (scene.running) {
                scene.street.forEach(piece -> flow(scene.rules, piece, now));
            } else if (now > scene.madeAt && (delivered(scene) || now - scene.madeAt >= READY_LIMIT)) {
                // 승객의 화면에 모델이 생긴 뒤에 움직여야 처음부터 흐른다
                scene.running = true;
                scene.street.forEach(piece -> {
                    piece.endsAt = now + piece.flow.ticksToEnd(piece.start);
                    glide(scene.rules, piece, now);
                });
                if (!scene.released) {
                    lighten(scene.player);
                }
            }
        }
        if (scenes.isEmpty()) {
            task.cancel();
            task = null;
        }
    }

    private static boolean delivered(Scene scene) {
        return scene.entities.stream().allMatch(entity -> entity.getTrackedBy().contains(scene.player));
    }

    /** 뒤쪽 끝에 닿은 조각을 앞으로 되돌리고, 다음 틱부터 다시 흘려보낸다. 한 틱에 둘 다 하면 되돌아가는 모습이 보인다. */
    private static void flow(TaxiScene rules, Piece piece, long now) {
        if (piece.waiting) {
            piece.waiting = false;
            glide(rules, piece, now);
        } else if (now >= piece.endsAt) {
            piece.waiting = true;
            piece.endsAt += piece.flow.ticksToEnd(piece.flow.reach());
            move(rules, piece, piece.flow.offset(piece.endsAt - now - 1), 0);
        }
    }

    private static void glide(TaxiScene rules, Piece piece, long now) {
        move(rules, piece, -piece.flow.reach(), (int) Math.max(1, Math.round(piece.endsAt - now)));
    }

    private static void move(TaxiScene rules, Piece piece, double forward, int ticks) {
        piece.display.setInterpolationDelay(0);
        piece.display.setInterpolationDuration(ticks);
        piece.display.setTransformation(placed(rules, piece.flow.part(), forward));
    }

    /** 옮기려면 먼저 자리에서 일어나야 한다. 이 이벤트가 하차보다 먼저 온다. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        var scene = scenes.get(event.getPlayer().getUniqueId());
        if (scene != null) {
            scene.leaving = true;
        }
    }

    /** 웅크리거나 기절해도 좌석에 남는다. 바닥이 없어 내리면 떨어진다. 다른 곳으로 옮겨질 때만 내린다. */
    @EventHandler
    public void onDismount(EntityDismountEvent event) {
        if (event.getEntity() instanceof Player player && event.isCancellable()) {
            var scene = scenes.get(player.getUniqueId());
            if (scene != null && !scene.leaving && scene.seat.equals(event.getDismounted())) {
                event.setCancelled(true);
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        close(event.getPlayer());
        dark.remove(event.getPlayer().getUniqueId());
    }

    void shutdown() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        List.copyOf(scenes.values()).forEach(scene -> close(scene.player));
        plugin.getServer().getOnlinePlayers().forEach(this::lighten);
    }
}
