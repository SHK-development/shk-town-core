package kr.shkworld.shktown.service.transit;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import kr.shkworld.shktown.core.transit.BusRoute;
import kr.shkworld.shktown.core.transit.Station;
import kr.shkworld.shktown.core.transit.TransitConfig;
import kr.shkworld.shktown.core.transit.TransitMode;
import kr.shkworld.shktown.core.transit.TransitObjects;
import kr.shkworld.shktown.message.Messages;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/**
 * 정류장·승강장에 세워 두는 버스·택시와 도착 안내판, 기차 출발 안내 (TRANSIT-REQ-057·063·094). 등록한 지점만으로 만들므로 따로 설치하지 않는다.
 * 도착 안내는 정류장의 노선도 위에 띄우고, 노선도를 등록하지 않은 정류장에서는 안내를 우클릭해 탄다. 버스 모델은 켰을 때만({@code
 * objects.show-buses}) 세우며, 순환 버스는 시간표에서 서 있는 동안에만 보인다. 택시 표지판은 늘 서 있다.
 *
 * <p>근처에 플레이어가 있을 때만 엔티티를 만들고 월드에 저장하지 않는다. 우클릭은 {@link TransitClicks}가 받는다.
 */
public final class TransitDisplays {
    private static final int TICKS = 2;
    /** 근처에 플레이어가 있는지 보고 도착 안내를 고치는 간격({@link #TICKS} 단위). */
    private static final int SLOW_EVERY = 5;
    private static final double BOARD_HEIGHT = 2.4;
    /** 벽에 붙은 노선도의 안내를 벽 앞으로 떨어뜨리는 거리 (블록 가운데에서). */
    private static final double BOARD_FRONT = 0.7;
    private static final List<BlockFace> SIDES = List.of(BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST);

    /** 우클릭한 대상. {@code route}는 순환 버스일 때만 있다. */
    record Target(Station station, Optional<BusRoute> route) {
    }

    /** 한 자리. {@code look}이 없으면 글자만 띄우고 내용을 계속 고친다. {@code target}이 없으면 우클릭할 수 없다. */
    private static final class Place {
        final Optional<Target> target;
        final String world;
        final Optional<TransitObjects.Look> look;
        final TransitObjects.Spot spot;
        final String item;
        final Supplier<Component> label;
        /** 노선도 위의 안내면 그 정류장. 벽 속에 묻히지 않게 이쪽으로 난 면 앞에 띄운다. */
        final Optional<Station> map;
        boolean near;
        List<Entity> entities = List.of();
        TextDisplay text;

        Place(Optional<Target> target, String world, Optional<TransitObjects.Look> look, TransitObjects.Spot spot, String item,
              Supplier<Component> label) {
            this(target, world, look, spot, item, label, Optional.empty());
        }

        Place(Optional<Target> target, String world, Optional<TransitObjects.Look> look, TransitObjects.Spot spot, String item,
              Supplier<Component> label, Optional<Station> map) {
            this.target = target;
            this.world = world;
            this.look = look;
            this.spot = spot;
            this.item = item;
            this.label = label;
            this.map = map;
        }
    }

    private final JavaPlugin plugin;
    private final Messages messages;
    private final Supplier<TransitConfig> config;
    private final BusRides buses;
    private final Map<UUID, Target> targets = new HashMap<>();
    private final Set<String> missingItems = new HashSet<>();
    private List<Place> places = List.of();
    private BukkitTask task;
    private int turn;

    public TransitDisplays(JavaPlugin plugin, Messages messages, Supplier<TransitConfig> config, BusRides buses) {
        this.plugin = plugin;
        this.messages = messages;
        this.config = config;
        this.buses = buses;
    }

    /** 설정에 맞춰 자리를 다시 정한다. 엔티티는 다음 틱부터 근처에 사람이 있는 곳에만 생긴다. */
    public void reload() {
        clear();
        missingItems.clear();
        var current = config.get();
        var network = current.network();
        var objects = current.objects();
        var next = new ArrayList<Place>();
        for (var stop : network.stations(TransitMode.BUS)) {
            var routes = network.routesServing(stop.id());
            var standing = new ArrayList<BusRoute>();
            if (objects.showBuses()) {
                routes.stream().filter(BusRoute::scheduled).forEach(standing::add);
                routes.stream().filter(route -> !route.scheduled()).findFirst().ifPresent(standing::add);
            }
            for (int slot = 0; slot < standing.size(); slot++) {
                var route = standing.get(slot);
                next.add(new Place(Optional.of(new Target(stop, Optional.of(route).filter(BusRoute::scheduled))), stop.world(), Optional.of(objects.bus()),
                        objects.spot(stop, objects.bus(), slot, standing.size()), route.item().orElse(objects.bus().item()),
                        () -> messages.get(route.scheduled() ? "transit-use.bus.object" : "transit-use.bus.teleport-object",
                                "line", route.label())));
            }
            var maps = TransitObjects.boards(network.maps(stop.id()));
            for (var map : maps) {
                next.add(new Place(Optional.empty(), map.world(), Optional.empty(), new TransitObjects.Spot(Math.floor(map.x()) + 0.5,
                        Math.floor(map.y()) + 1.1, Math.floor(map.z()) + 0.5, 0), "", () -> arrivals(stop, config.get()), Optional.of(stop)));
            }
            if (maps.isEmpty() && (!objects.showBuses() || routes.stream().anyMatch(BusRoute::scheduled))) {
                next.add(new Place(Optional.of(new Target(stop, Optional.empty())), stop.world(), Optional.empty(),
                        new TransitObjects.Spot(stop.x(), stop.y() + BOARD_HEIGHT, stop.z(), stop.yaw()), "", () -> arrivals(stop, config.get())));
            }
        }
        for (var stand : network.stations(TransitMode.TAXI)) {
            next.add(new Place(Optional.of(new Target(stand, Optional.empty())), stand.world(), Optional.of(objects.taxiStand()),
                    objects.spot(stand, objects.taxiStand(), 0, 1), objects.taxiStand().item(),
                    () -> messages.get("transit-use.taxi.object", "station", stand.name())));
        }
        if (current.train().open()) {
            current.train().ends().stream().flatMap(end -> end.sign().stream()).forEach(sign -> next.add(new Place(Optional.empty(),
                    sign.world(), Optional.empty(), new TransitObjects.Spot(sign.x(), sign.y(), sign.z(), sign.yaw()), "",
                    () -> messages.get("transit-use.train.sign", "seconds",
                            String.valueOf(config.get().train().secondsToDeparture(System.currentTimeMillis()))))));
        }
        places = List.copyOf(next);
        if (places.isEmpty() && task != null) {
            task.cancel();
            task = null;
        } else if (!places.isEmpty() && task == null) {
            task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, TICKS, TICKS);
        }
    }

    /** 이 엔티티가 교통 오브젝트면 무엇인지. */
    Optional<Target> at(Entity entity) {
        return Optional.ofNullable(targets.get(entity.getUniqueId()));
    }

    private void tick() {
        boolean slow = turn++ % SLOW_EVERY == 0;
        var current = config.get();
        for (var place : places) {
            if (slow) {
                place.near = near(place, current.objects().viewDistance());
            }
            boolean show = place.near
                    && place.target.filter(target -> target.route().isPresent())
                            .map(target -> buses.stoppedAt(target.route().get(), target.station().id())).orElse(true);
            if (!show) {
                remove(place);
                continue;
            }
            boolean fresh = place.entities.isEmpty();
            if (fresh || !place.entities.stream().allMatch(Entity::isValid)) { // 청크가 내려갔다 올라왔거나 누가 지웠다
                remove(place);
                spawn(place);
                if (fresh && place.target.flatMap(Target::route).isPresent()) {
                    var at = place.entities.getFirst().getLocation();
                    at.getWorld().playSound(at, Sound.BLOCK_NOTE_BLOCK_BELL, 0.5F, 1.2F);
                }
            } else if (slow && place.look.isEmpty()) {
                place.text.text(place.label.get());
            }
        }
    }

    private boolean near(Place place, double distance) {
        var world = plugin.getServer().getWorld(place.world);
        if (world == null || !world.isChunkLoaded((int) Math.floor(place.spot.x()) >> 4, (int) Math.floor(place.spot.z()) >> 4)) {
            return false;
        }
        var at = location(world, place, 0);
        return world.getPlayers().stream().anyMatch(player -> player.getLocation().distanceSquared(at) <= distance * distance);
    }

    private static Location location(World world, Place place, double up) {
        return new Location(world, place.spot.x(), place.spot.y() + up, place.spot.z(), place.spot.yaw(), 0);
    }

    private void spawn(Place place) {
        var world = plugin.getServer().getWorld(place.world);
        var made = new ArrayList<Entity>();
        if (place.look.isPresent()) {
            var look = place.look.get();
            var fallback = place.target.filter(target -> target.station().mode() == TransitMode.TAXI).isPresent() ? Material.ORANGE_CONCRETE : Material.YELLOW_CONCRETE;
            made.add(world.spawn(location(world, place, look.up()), ItemDisplay.class, display -> {
                display.setPersistent(false);
                display.setItemStack(item(place.item, fallback));
                display.setTransformation(new Transformation(new Vector3f(),
                        new AxisAngle4f((float) Math.toRadians(look.turn()), 0, 1, 0),
                        new Vector3f(look.scaleX(), look.scaleY(), look.scaleZ()), new AxisAngle4f()));
            }));
        }
        var at = location(world, place, place.look.map(look -> look.clickHeight() + 0.3).orElse(0.0));
        place.map.ifPresent(stop -> at.add(front(at.clone().subtract(0, 1, 0).getBlock(), stop)));
        place.text = world.spawn(at, TextDisplay.class, display -> {
            display.setPersistent(false);
            display.text(place.label.get());
            display.setBillboard(Display.Billboard.CENTER);
            display.setShadowed(true);
        });
        made.add(place.text);
        place.target.ifPresent(target -> made.add(clickBox(world, place, target)));
        place.entities = List.copyOf(made);
    }

    /** 노선도가 벽 블록이면 비어 있는 옆면 중 정류장에 가까운 쪽으로 옮길 거리. 버튼처럼 벽 앞에 놓인 블록은 그대로 둔다. */
    private static Vector front(Block map, Station stop) {
        if (!map.isCollidable()) {
            return new Vector();
        }
        return SIDES.stream().filter(side -> !map.getRelative(side).isCollidable())
                .min(Comparator.comparingDouble(side -> Math.hypot(map.getX() + 0.5 + side.getModX() - stop.x(),
                        map.getZ() + 0.5 + side.getModZ() - stop.z())))
                .map(side -> side.getDirection().multiply(BOARD_FRONT)).orElseGet(Vector::new);
    }

    private Entity clickBox(World world, Place place, Target target) {
        float width = place.look.map(TransitObjects.Look::clickWidth).orElse(1.6F);
        float height = place.look.map(TransitObjects.Look::clickHeight).orElse(0.9F);
        var click = world.spawn(location(world, place, 0), Interaction.class, interaction -> {
            interaction.setPersistent(false);
            interaction.setInteractionWidth(width);
            interaction.setInteractionHeight(height);
            interaction.setResponsive(true);
        });
        targets.put(click.getUniqueId(), target);
        return click;
    }

    /** 정류장 이름과 노선별 다음 버스. */
    private Component arrivals(Station stop, TransitConfig current) {
        var lines = new ArrayList<Component>();
        lines.add(messages.get("transit-use.bus.board-name", "station", stop.name()));
        for (var arrival : buses.arrivals(current, stop, fare -> true)) {
            lines.add(messages.get(arrival.here() ? "transit-use.bus.board-here" : "transit-use.bus.board-coming",
                    "line", arrival.route().label(), "seconds", String.valueOf(arrival.seconds())));
        }
        current.network().routesServing(stop.id()).stream().filter(route -> !route.scheduled())
                .forEach(route -> lines.add(messages.get("transit-use.bus.teleport-object", "line", route.label())));
        return Component.join(JoinConfiguration.newlines(), lines);
    }

    /** 바닐라 재질 또는 CraftEngine 아이템. 없으면 한 번 알리고 {@code fallback}으로 보여 준다. */
    private ItemStack item(String id, Material fallback) {
        return TransitItems.find(id).orElseGet(() -> {
            if (missingItems.add(id)) {
                plugin.getLogger().warning("교통 오브젝트 아이템 " + id + "이(가) 없어 " + fallback.getKey() + "(으)로 표시합니다.");
            }
            return new ItemStack(fallback);
        });
    }

    private void remove(Place place) {
        for (var entity : place.entities) {
            targets.remove(entity.getUniqueId());
            entity.remove();
        }
        place.entities = List.of();
        place.text = null;
    }

    private void clear() {
        places.forEach(this::remove);
        places = List.of();
    }

    public void shutdown() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        clear();
    }
}
