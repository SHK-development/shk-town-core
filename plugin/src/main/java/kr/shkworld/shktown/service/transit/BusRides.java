package kr.shkworld.shktown.service.transit;

import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import kr.shkworld.shktown.core.transit.BlockedState;
import kr.shkworld.shktown.core.transit.BusRoute;
import kr.shkworld.shktown.core.transit.BusSchedule;
import kr.shkworld.shktown.core.transit.BusTrip;
import kr.shkworld.shktown.core.transit.BusView;
import kr.shkworld.shktown.core.transit.Station;
import kr.shkworld.shktown.core.transit.TransitConfig;
import kr.shkworld.shktown.core.transit.TransitMenu;
import kr.shkworld.shktown.core.transit.TransitMode;
import kr.shkworld.shktown.core.transit.TransitNetwork;
import kr.shkworld.shktown.core.transit.TripPolicy;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.alpha.PlayEvents;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * 순환 버스의 승객 (TRANSIT-REQ-053·057~060). 버스 자체는 모두에게 같은 시간표({@link BusSchedule})일 뿐이고 승객이 없어도 돈다.
 * 여기서는 타고 있는 사람만 다루며, 탄 사람이 없으면 아무 작업도 돌지 않는다.
 *
 * <p>버스가 서 있을 때 타면 {@link TripService}로 요금을 한 번 받고 노선의 객실로 옮긴다. 하차벨을 누르면 다음 정류장에서,
 * 프리미엄 이용자가 예약하면 그 정류장에서 내리고, 그 밖에는 계속 타고 있는다. 돌아갈 정류장을 플레이어 데이터(PDC)에 적어
 * 두어, 접속이 끊기거나 서버가 꺼져도 다음 접속 때 객실에 갇히지 않는다.
 *
 * <p>모든 메서드는 메인 스레드에서 부른다.
 */
public final class BusRides implements Listener {
    private static final int CHECK_TICKS = 5;
    /** 하차 자리가 막혀 있을 때 다음 정류장에서 다시 해 보는 횟수. 넘으면 버스를 탔던 자리로 돌려보낸다. */
    private static final int MAX_ALIGHT_FAILURES = 3;
    private static final Title.Times ARRIVAL_TIMES =
            Title.Times.times(Duration.ofMillis(200), Duration.ofMillis(1500), Duration.ofMillis(300));

    private final JavaPlugin plugin;
    private final Messages messages;
    private final Supplier<TransitConfig> config;
    private final Function<Player, Set<BlockedState>> activeStates;
    /** 결제 확인을 쓸 수 없으면 null (그때는 {@link #board}가 불리지 않는다). */
    private final TripService trips;
    private final SafeTeleportMover mover;
    private final PlayEvents events;
    private final Predicate<Player> premium;
    private final NamespacedKey returnKey;
    /** 요금을 내고 타는 중인 플레이어. 이때는 다른 이용을 받지 않는다. */
    private final Set<UUID> boarding = new HashSet<>();
    private final Map<UUID, Ride> riding = new HashMap<>();
    private BukkitTask task;

    /** 버스에 탄 사람. */
    private static final class Ride {
        final Player player;
        final BusTrip trip;
        final BusRoute.Cabin cabin;
        /** 버스를 탄 자리. 어느 정류장에도 내릴 수 없을 때 돌아갈 곳. */
        final Location boardedAt;
        final BossBar bar = BossBar.bossBar(Component.empty(), 1, BossBar.Color.BLUE, BossBar.Overlay.PROGRESS);
        /** 마지막으로 선 정류장. */
        Station stop;
        /** 순간이동이 끝나지 않았다. */
        boolean moving;
        int alightFailures;

        Ride(Player player, BusTrip trip, BusRoute.Cabin cabin, Station stop, Location boardedAt) {
            this.player = player;
            this.trip = trip;
            this.cabin = cabin;
            this.stop = stop;
            this.boardedAt = boardedAt;
        }
    }

    public BusRides(JavaPlugin plugin, Messages messages, Supplier<TransitConfig> config,
                    Function<Player, Set<BlockedState>> activeStates, TripService trips, SafeTeleportMover mover,
                    PlayEvents events, Predicate<Player> premium) {
        this.plugin = plugin;
        this.messages = messages;
        this.config = config;
        this.activeStates = activeStates;
        this.trips = trips;
        this.mover = mover;
        this.events = events;
        this.premium = premium;
        this.returnKey = new NamespacedKey(plugin, "transit_bus_return");
    }

    // --- 조회 ---

    public boolean riding(Player player) {
        return riding.containsKey(player.getUniqueId());
    }

    boolean boarding(Player player) {
        return boarding.contains(player.getUniqueId());
    }

    /** 이 정류장에 서는 순환 노선별로 다음 버스가 올 때까지, 서 있으면 떠날 때까지 남은 시간. */
    List<TransitMenu.Arrival> arrivals(TransitConfig current, Station stop) {
        long tick = now();
        return current.network().routesServing(stop.id()).stream().filter(BusRoute::scheduled).map(route -> {
            var schedule = new BusSchedule(route);
            var ticks = schedule.ticksUntil(tick, schedule.boardingLeg(tick, stop.id()));
            var fare = route.fare().or(current::busFare).map(OptionalLong::of).orElse(OptionalLong.empty());
            return new TransitMenu.Arrival(route, ticks == 0,
                    BusSchedule.seconds(ticks == 0 ? schedule.at(tick).ticksLeft() : ticks), fare);
        }).toList();
    }

    /** 이 노선의 버스가 지금 이 정류장에 서 있는가. */
    boolean stoppedAt(BusRoute route, String stopId) {
        var schedule = new BusSchedule(route);
        var phase = schedule.at(now());
        return phase.stopped() && schedule.stopOf(phase.leg()).equals(stopId);
    }

    /** 버스 화면에 보일 값. 타고 있지 않으면 비어 있다. */
    public Optional<BusView> view(Player player) {
        return Optional.ofNullable(riding.get(player.getUniqueId())).map(ride -> {
            var phase = ride.trip.phase(now());
            return new BusView(phase.stopped(), ride.trip.route(), ride.trip.currentStop(), ride.trip.nextStop(),
                    BusSchedule.seconds(phase.ticksLeft()), ride.trip.destination(), ride.trip.bell(), premium.test(player),
                    stops(ride.trip.route()));
        });
    }

    private List<Station> stops(BusRoute route) {
        var network = config.get().network();
        return route.stops().stream().map(id -> network.station(TransitMode.BUS, id)).flatMap(Optional::stream).toList();
    }

    private long now() {
        return plugin.getServer().getCurrentTick();
    }

    // --- 탑승 ---

    /** 정류장에 서 있는 버스에 탄다. 요금은 객실로 옮긴 때에만 받는다. 부르는 쪽이 이미 타고 있거나 이용 중인지 확인한다. */
    void board(Player player, BusRoute route, Station stop) {
        if (!stoppedAt(route, stop.id())) {
            messages.send(player, "transit-use.bus.not-stopped", "line", route.label());
            return;
        }
        var id = player.getUniqueId();
        var leg = new BusSchedule(route).at(now()).leg();
        var boardedAt = player.getLocation();
        var decision = new TripPolicy(config.get()).decideBoarding(route, stop.id(), activeStates.apply(player));
        // 요금을 받은 뒤 실제로 태웠는지는 결과 기록과 별개다: 기록이 실패해도 객실로 옮긴 승객은 끝까지 태워 내려 준다.
        var boarded = new boolean[1];
        TripMover boardMover = (rider, cabin, range, done) -> {
            if (!rider.isOnline()) {
                done.accept(new TripFareService.Move.Failed(SafeTeleportMover.PLAYER_OFFLINE));
                return;
            }
            rememberReturn(rider, stop);
            mover.move(rider, cabin, range, moved -> {
                if (moved instanceof TripFareService.Move.Failed) {
                    forgetReturn(rider);
                } else {
                    boarded[0] = true;
                }
                done.accept(moved);
            });
        };
        boarding.add(id);
        trips.ride(player, TransitMode.BUS, decision, boardMover, outcome -> {
            boarding.remove(id);
            if (!player.isOnline()) {
                return; // 객실로 옮긴 뒤 나갔으면 다음 접속 때 정류장으로 돌아간다
            }
            if (!boarded[0]) {
                messages.show(player, TripMessages.of(messages, outcome));
                events.record(player, TransitUse.EVENT_REFUSED, "bus_" + TransitUse.kind(outcome));
                return;
            }
            riding.put(id, new Ride(player, new BusTrip(route, leg), route.cabin().orElseThrow(), stop, boardedAt));
            if (task == null) {
                task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 1, CHECK_TICKS);
            }
            if (outcome instanceof TripOutcome.Arrived arrived) {
                messages.send(player, "transit-use.bus.boarded", "line", route.label(), "fare",
                        String.format("%,d", arrived.fare()), "bell", bellHint(route.cabin().orElseThrow()));
            } else {
                messages.show(player, TripMessages.of(messages, outcome));
            }
            events.record(player, TransitUse.EVENT_RIDE, TransitMode.BUS.key());
        });
    }

    private void tick() {
        List.copyOf(riding.values()).forEach(this::tickRide);
        if (riding.isEmpty()) {
            task.cancel();
            task = null;
        }
    }

    // --- 탑승 중 ---

    private void tickRide(Ride ride) {
        if (ride.moving) {
            return;
        }
        var current = config.get();
        if (!near(ride.player, ride.cabin.spot(), ride.cabin.radius())) {
            // 걸어서 벗어났거나 다른 기능이 옮겼다. 지금 자리를 그대로 둔다.
            end(ride);
            messages.send(ride.player, "transit-use.bus.left");
            return;
        }
        if (blocked(ride.player, current)) {
            putOff(ride, "blocked");
            return;
        }
        if (!current.network().route(ride.trip.route().id()).equals(Optional.of(ride.trip.route()))) {
            putOff(ride, "route-changed");
            return;
        }
        BusTrip.Arrival arrival = null;
        for (var next = ride.trip.advance(now()); next.isPresent(); next = ride.trip.advance(now())) {
            arrival = next.get();
            if (arrival.alight()) {
                break;
            }
        }
        if (arrival != null) {
            var stop = current.network().station(TransitMode.BUS, arrival.stopId()).orElseThrow();
            if (arrival.alight()) {
                alight(ride, stop);
                return;
            }
            passStop(ride, stop);
        }
        var phase = ride.trip.phase(now());
        var total = 20F * (phase.stopped() ? ride.trip.route().stopSeconds() : ride.trip.route().moveSeconds());
        show(ride.player, ride.bar, phase.stopped() ? BossBar.Color.BLUE : BossBar.Color.YELLOW, phase.ticksLeft() / total,
                phase.stopped() ? "stopped-bar" : "moving-bar", ride.trip.route(), BusSchedule.seconds(phase.ticksLeft()));
        ride.player.sendActionBar(messages.get(
                "transit-use.bus." + (ride.trip.bell() ? "bell-action" : phase.stopped() ? "stopped-action" : "moving-action"),
                "current", name(current, ride.trip.currentStop()), "next", name(current, ride.trip.nextStop())));
    }

    /** 내리지 않는 정류장에 섰다. */
    private void passStop(Ride ride, Station stop) {
        ride.stop = stop;
        rememberReturn(ride.player, stop);
        ride.player.showTitle(Title.title(messages.get("transit-use.bus.stop-title", "station", stop.name()),
                messages.get("transit-use.bus.stop-subtitle", "bell", bellHint(ride.cabin)), ARRIVAL_TIMES));
        chime(ride.player);
    }

    private void alight(Ride ride, Station stop) {
        var player = ride.player;
        ride.moving = true;
        mover.move(player, stop, config.get().searchRange(), moved -> {
            ride.moving = false;
            if (riding.get(player.getUniqueId()) != ride) {
                return; // 그사이 접속을 끊었다
            }
            if (moved instanceof TripFareService.Move.Moved) {
                end(ride);
                messages.send(player, "transit-use.bus.alighted", "station", stop.name());
                chime(player);
                return;
            }
            plugin.getLogger().warning("버스 승객을 정류장 " + stop.id() + "에 내리지 못했습니다: " + moved);
            if (++ride.alightFailures >= MAX_ALIGHT_FAILURES) {
                returnToBoarding(ride);
                return;
            }
            ride.trip.alightAtNextStop();
            messages.send(player, "transit-use.bus.stop-blocked", "station", stop.name());
        });
    }

    /** 더 탈 수 없게 되었다: 마지막으로 선 정류장에 내린다. */
    private void putOff(Ride ride, String reason) {
        ride.moving = true;
        mover.move(ride.player, ride.stop, config.get().searchRange(), moved -> {
            ride.moving = false;
            if (riding.get(ride.player.getUniqueId()) != ride) {
                return;
            }
            if (moved instanceof TripFareService.Move.Moved) {
                end(ride);
                messages.send(ride.player, "transit-use.bus.put-off." + reason, "station", ride.stop.name());
            } else {
                returnToBoarding(ride);
            }
        });
    }

    private void returnToBoarding(Ride ride) {
        ride.moving = true;
        ride.player.teleportAsync(ride.boardedAt).whenComplete((moved, error) ->
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    ride.moving = false;
                    if (riding.get(ride.player.getUniqueId()) != ride) {
                        return;
                    }
                    if (error == null && Boolean.TRUE.equals(moved)) {
                        end(ride);
                        messages.send(ride.player, "transit-use.bus.returned");
                    } // 실패하면 다음 정류장에서 다시 내린다
                }));
    }

    private void end(Ride ride) {
        riding.remove(ride.player.getUniqueId());
        ride.player.hideBossBar(ride.bar);
        forgetReturn(ride.player);
    }

    // --- 하차 ---

    /** 하차벨. 정차 중이면 바로, 이동 중이면 다음 정류장에서 내린다. 누른 벨은 취소되지 않는다. */
    public void ring(Player player) {
        var ride = ready(player);
        if (ride == null) {
            return;
        }
        if (ride.trip.ring(now())) {
            alight(ride, ride.stop);
            return;
        }
        messages.send(player, "transit-use.bus.bell-on", "station", name(config.get(), ride.trip.nextStop()));
        chime(player);
    }

    /** 내릴 정류장을 예약한다 (프리미엄 하차, TRANSIT-REQ-060). 예약한 곳을 다시 고르면 취소한다. */
    public void reserve(Player player, String stopId) {
        var ride = ready(player);
        if (ride == null) {
            return;
        }
        if (!premium.test(player)) {
            messages.send(player, "transit-use.bus.premium-only");
            return;
        }
        var id = TransitNetwork.key(stopId);
        if (!ride.trip.reserve(id)) {
            messages.send(player, "transit-use.bus.cannot-reserve");
            return;
        }
        messages.send(player, ride.trip.destination().isEmpty() ? "transit-use.bus.reserve-cancelled" : "transit-use.bus.reserved",
                "station", name(config.get(), id));
        chime(player);
    }

    /** 하차를 다룰 수 있는 탑승. 타고 있지 않거나 옮기는 중이면 알리고 null. */
    private Ride ready(Player player) {
        var ride = riding.get(player.getUniqueId());
        if (ride == null || ride.moving) {
            messages.send(player, ride == null ? "transit-use.bus.not-riding" : "transit-use.in-use");
            return null;
        }
        return ride;
    }

    /** 하차벨을 누르는 방법. */
    private Component bellHint(BusRoute.Cabin cabin) {
        return messages.get(cabin.bells().isEmpty() ? "transit-use.bus.bell-by-sneak" : "transit-use.bus.bell-by-click");
    }

    /** 타고 있는 노선의 객실. */
    Optional<BusRoute.Cabin> cabin(Player player) {
        return Optional.ofNullable(riding.get(player.getUniqueId())).map(ride -> ride.cabin);
    }

    /** 타고 있는 노선의 정류장 id (탭 완성). */
    public List<String> routeStops(Player player) {
        var ride = riding.get(player.getUniqueId());
        return ride == null ? List.of() : ride.trip.route().stops();
    }

    /** 객실에 하차벨을 등록하기 전에는 웅크리기가 하차벨을 대신한다. */
    @EventHandler
    public void onSneak(PlayerToggleSneakEvent event) {
        var ride = riding.get(event.getPlayer().getUniqueId());
        if (event.isSneaking() && ride != null && !ride.moving && ride.cabin.bells().isEmpty()) {
            ring(event.getPlayer());
        }
    }

    // --- 접속 종료·재접속 ---

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        riding.remove(event.getPlayer().getUniqueId()); // 돌아갈 정류장은 플레이어 데이터에 남아 있다
    }

    /** 객실에서 접속이 끊긴 승객을 마지막 정류장으로 돌려놓는다. */
    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        var player = event.getPlayer();
        var saved = player.getPersistentDataContainer().get(returnKey, PersistentDataType.STRING);
        if (saved == null) {
            return;
        }
        var target = parseReturn(saved);
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (target.isEmpty()) {
                returnToSpawn(player);
                return;
            }
            mover.moveTo(player, target.get(), config.get().searchRange(), moved -> {
                if (moved instanceof TripFareService.Move.Moved) {
                    forgetReturn(player);
                    messages.send(player, "transit-use.bus.rejoined");
                } else if (player.isOnline()) {
                    returnToSpawn(player);
                }
            });
        });
    }

    private void returnToSpawn(Player player) {
        player.teleportAsync(player.getWorld().getSpawnLocation()).thenAccept(moved ->
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    if (moved && player.isOnline()) {
                        forgetReturn(player);
                        messages.send(player, "transit-use.bus.rejoined");
                    }
                }));
    }

    private void rememberReturn(Player player, Station stop) {
        player.getPersistentDataContainer().set(returnKey, PersistentDataType.STRING, formatReturn(stop));
    }

    private void forgetReturn(Player player) {
        player.getPersistentDataContainer().remove(returnKey);
    }

    static String formatReturn(Station stop) {
        return String.join(";", stop.id(), stop.world(), Double.toString(stop.x()), Double.toString(stop.y()),
                Double.toString(stop.z()), Float.toString(stop.yaw()), Float.toString(stop.pitch()));
    }

    static Optional<SafeTeleportMover.Target> parseReturn(String saved) {
        var parts = saved.split(";");
        if (parts.length != 7) {
            return Optional.empty();
        }
        try {
            return Optional.of(new SafeTeleportMover.Target(parts[0], parts[1], Double.parseDouble(parts[2]),
                    Double.parseDouble(parts[3]), Double.parseDouble(parts[4]), Float.parseFloat(parts[5]),
                    Float.parseFloat(parts[6])));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    // --- 공통 ---

    private boolean blocked(Player player, TransitConfig current) {
        return activeStates.apply(player).stream().anyMatch(current.blocked()::contains);
    }

    private static boolean near(Player player, Station station, double radius) {
        var at = player.getLocation();
        return at.getWorld().getName().equals(station.world())
                && at.distanceSquared(new Location(at.getWorld(), station.x(), station.y(), station.z())) <= radius * radius;
    }

    private static String name(TransitConfig current, String stopId) {
        return current.network().station(TransitMode.BUS, stopId).map(Station::name).orElse(stopId);
    }

    private void show(Player player, BossBar bar, BossBar.Color color, float progress, String key, BusRoute route, int seconds) {
        bar.name(messages.get("transit-use.bus." + key, "line", route.label(), "seconds", String.valueOf(seconds)));
        bar.color(color);
        bar.progress(Math.clamp(progress, 0F, 1F));
        player.showBossBar(bar);
    }

    private static void chime(Player player) {
        player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.6F, 1F);
    }

    /** 플러그인이 꺼진다. 객실의 승객은 다음 접속 때 {@link #onJoin}이 정류장으로 돌려놓는다. */
    void shutdown() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        riding.values().forEach(ride -> ride.player.hideBossBar(ride.bar));
        boarding.clear();
        riding.clear();
    }
}
