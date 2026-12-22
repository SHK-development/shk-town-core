package kr.shkworld.shktown.service.transit;

import java.time.Duration;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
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
 * 순환버스의 승객 (TRANSIT-REQ-050~056). 버스 자체는 시간표({@link BusSchedule})일 뿐이고, 여기서는 정류장에서 기다리는 사람과
 * 타고 있는 사람만 다룬다. 기다리거나 탄 사람이 없으면 아무 작업도 돌지 않는다.
 *
 * <p>버스가 정류장에 서면 {@link TripService}로 요금을 한 번 받고 태운다. 객실이 있으면 객실로 옮기고, 없으면 정차할 때마다
 * 승객을 그 정류장으로 옮긴다. 내릴 곳에 서거나 하차 벨을 누른 다음 정류장에서 내리며, 한 바퀴를 돌면 내린다. 객실에 있는 동안은
 * 돌아갈 정류장을 플레이어 데이터(PDC)에 적어 두어, 접속이 끊기거나 서버가 꺼져도 다음 접속 때 객실에 갇히지 않는다.
 *
 * <p>모든 메서드는 메인 스레드에서 부른다.
 */
public final class BusRides implements Listener {
    private static final int CHECK_TICKS = 5;
    /** 대기·객실 없는 탑승 중 정류장 반경에서 이만큼(블록)은 더 벗어나도 봐준다. 반경 끝에 선 사람이 바로 취소되지 않게 한다. */
    private static final double LEAVE_MARGIN = 2;
    /** 하차 자리가 막혀 있을 때 다음 정류장에서 다시 해 보는 횟수. 넘으면 버스를 탔던 자리로 돌려보낸다. */
    private static final int MAX_ALIGHT_FAILURES = 3;
    private static final Title.Times ARRIVAL_TIMES =
            Title.Times.times(Duration.ofMillis(200), Duration.ofMillis(1500), Duration.ofMillis(300));

    private final JavaPlugin plugin;
    private final Messages messages;
    private final Supplier<TransitConfig> config;
    private final Function<Player, Set<BlockedState>> activeStates;
    /** 결제 확인을 쓸 수 없으면 null (그때는 {@link #queue}가 불리지 않는다). */
    private final TripService trips;
    private final SafeTeleportMover mover;
    private final PlayEvents events;
    private final NamespacedKey returnKey;
    private final Map<UUID, Waiting> waiting = new HashMap<>();
    private final Map<UUID, Ride> riding = new HashMap<>();
    private BukkitTask task;

    /** 정류장에서 버스를 기다리는 사람. */
    private static final class Waiting {
        final Player player;
        final Station from;
        final String destination;
        final BossBar bar = BossBar.bossBar(Component.empty(), 1, BossBar.Color.WHITE,
                BossBar.Overlay.PROGRESS);
        /** 요금을 내고 타는 중 (취소할 수 없다). */
        boolean boarding;

        Waiting(Player player, Station from, String destination) {
            this.player = player;
            this.from = from;
            this.destination = destination;
        }
    }

    /** 버스에 탄 사람. */
    private static final class Ride {
        final Player player;
        final BusTrip trip;
        final BusRoute.Cabin cabin;
        /** 버스를 탄 자리. 어느 정류장에도 내릴 수 없을 때 돌아갈 곳. */
        final Location boardedAt;
        final BossBar bar;
        /** 마지막으로 선 정류장. 객실이 없으면 승객이 실제로 서 있는 정류장이다. */
        Station stop;
        /** 순간이동이 끝나지 않았다. */
        boolean moving;
        int alightFailures;

        Ride(Player player, BusTrip trip, BusRoute.Cabin cabin, Station stop, Location boardedAt, BossBar bar) {
            this.player = player;
            this.trip = trip;
            this.cabin = cabin;
            this.stop = stop;
            this.boardedAt = boardedAt;
            this.bar = bar;
        }
    }

    /** 어느 정류장에 가장 먼저 오는 버스. */
    private record Call(BusRoute route, long leg, long ticks) {
    }

    public BusRides(JavaPlugin plugin, Messages messages, Supplier<TransitConfig> config,
                    Function<Player, Set<BlockedState>> activeStates, TripService trips, SafeTeleportMover mover,
                    PlayEvents events) {
        this.plugin = plugin;
        this.messages = messages;
        this.config = config;
        this.activeStates = activeStates;
        this.trips = trips;
        this.mover = mover;
        this.events = events;
        this.returnKey = new NamespacedKey(plugin, "transit_bus_return");
    }

    // --- 조회 ---

    public boolean active(Player player) {
        return waiting.containsKey(player.getUniqueId()) || riding.containsKey(player.getUniqueId());
    }

    public boolean riding(Player player) {
        return riding.containsKey(player.getUniqueId());
    }

    /** 이 구간을 가는 노선과, 그 버스가 출발 정류장에 올 때까지 남은 초. */
    Optional<TransitMenu.BusCall> nextBus(TransitConfig current, String fromId, String toId) {
        return call(current, fromId, toId).map(call -> new TransitMenu.BusCall(
                call.route().name(), BusSchedule.seconds(call.ticks())));
    }

    /** 버스 화면에 보일 값. 기다리거나 타고 있지 않으면 비어 있다. */
    public Optional<BusView> view(Player player) {
        var ride = riding.get(player.getUniqueId());
        if (ride != null) {
            var phase = ride.trip.phase(now());
            return Optional.of(new BusView(phase.stopped() ? BusView.State.STOPPED : BusView.State.MOVING, ride.trip.route(),
                    ride.trip.currentStop(), ride.trip.nextStop(), BusSchedule.seconds(phase.ticksLeft()),
                    ride.trip.destination(), ride.trip.bell(), stops(ride.trip.route())));
        }
        var wait = waiting.get(player.getUniqueId());
        if (wait == null) {
            return Optional.empty();
        }
        return call(config.get(), wait.from.id(), wait.destination).map(call -> {
            var schedule = new BusSchedule(call.route());
            long leg = schedule.at(now()).leg();
            return new BusView(BusView.State.WAITING, call.route(), schedule.stopOf(leg), schedule.stopOf(leg + 1),
                    BusSchedule.seconds(call.ticks()), wait.destination, false, stops(call.route()));
        });
    }

    private List<Station> stops(BusRoute route) {
        var network = config.get().network();
        return route.stops().stream().map(id -> network.station(TransitMode.BUS, id)).flatMap(Optional::stream).toList();
    }

    private Optional<Call> call(TransitConfig current, String fromId, String toId) {
        long tick = now();
        return current.busRoutes(fromId, toId).stream().map(route -> {
            var schedule = new BusSchedule(route);
            long leg = schedule.boardingLeg(tick, fromId);
            return new Call(route, leg, schedule.ticksUntil(tick, leg));
        }).min(Comparator.comparingLong(Call::ticks));
    }

    private long now() {
        return plugin.getServer().getCurrentTick();
    }

    // --- 대기와 탑승 ---

    /** {@code from}에서 {@code to}로 가는 버스를 기다린다. 이미 기다리는 중이면 내릴 곳을 바꾼다. */
    void queue(Player player, Station from, Station to, long fare) {
        var call = call(config.get(), from.id(), to.id());
        if (call.isEmpty()) {
            messages.send(player, "transit.refused.no-route");
            return;
        }
        stopWaiting(player.getUniqueId());
        var wait = new Waiting(player, from, to.id());
        waiting.put(player.getUniqueId(), wait);
        messages.send(player, "transit-use.bus.queued", "line", call.get().route().label(), "station", to.name(),
                "seconds", String.valueOf(BusSchedule.seconds(call.get().ticks())), "fare", String.format("%,d", fare));
        if (task == null) {
            task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 1, CHECK_TICKS);
        }
    }

    /** 요금을 내고 타는 중인가. 이때는 다른 이용이나 취소를 받지 않는다. */
    boolean boarding(Player player) {
        var wait = waiting.get(player.getUniqueId());
        return wait != null && wait.boarding;
    }

    private void tick() {
        List.copyOf(waiting.values()).forEach(this::tickWaiting);
        List.copyOf(riding.values()).forEach(this::tickRide);
        if (waiting.isEmpty() && riding.isEmpty()) {
            task.cancel();
            task = null;
        }
    }

    private void tickWaiting(Waiting wait) {
        if (wait.boarding) {
            return;
        }
        var current = config.get();
        if (blocked(wait.player, current)) {
            cancelWaiting(wait, "blocked");
            return;
        }
        if (!near(wait.player, wait.from, current.boardRadius() + LEAVE_MARGIN)) {
            cancelWaiting(wait, "left");
            return;
        }
        var next = call(current, wait.from.id(), wait.destination);
        if (next.isEmpty()) {
            cancelWaiting(wait, "route");
            return;
        }
        var call = next.get();
        if (call.ticks() == 0) {
            board(wait, call, current);
            return;
        }
        var seconds = BusSchedule.seconds(call.ticks());
        var schedule = new BusSchedule(call.route());
        show(wait.player, wait.bar, BossBar.Color.WHITE,
                (float) call.ticks() / (schedule.ticksUntil(0, schedule.lap())), "waiting-bar", call.route(), seconds);
        wait.player.sendActionBar(messages.get("transit-use.bus.waiting-action", "station",
                name(current, wait.destination), "line", call.route().label()));
    }

    private void cancelWaiting(Waiting wait, String reason) {
        stopWaiting(wait.player.getUniqueId());
        messages.send(wait.player, "transit-use.bus.cancel." + reason);
        events.record(wait.player, TransitUse.EVENT_CANCEL, "bus_" + reason);
    }

    private void stopWaiting(UUID id) {
        var wait = waiting.remove(id);
        if (wait != null) {
            wait.player.hideBossBar(wait.bar);
        }
    }

    private void board(Waiting wait, Call call, TransitConfig current) {
        wait.boarding = true;
        var player = wait.player;
        var boardedAt = player.getLocation();
        // 요금을 받은 뒤 실제로 태웠는지는 결과 기록과 별개다: 기록이 실패해도 객실로 옮긴 승객은 끝까지 태워 내려 준다.
        var boarded = new boolean[1];
        var inCabin = new boolean[1];
        TripMover boardMover = (rider, to, range, done) -> {
            if (!rider.isOnline()) {
                done.accept(new TripFareService.Move.Failed(SafeTeleportMover.PLAYER_OFFLINE));
                return;
            }
            var cabin = call.route().cabin();
            if (cabin.isEmpty()) {
                boarded[0] = true;
                done.accept(new TripFareService.Move.Moved());
                return;
            }
            rememberReturn(rider, wait.from);
            mover.move(rider, cabin.get().spot(), range, moved -> {
                if (moved instanceof TripFareService.Move.Failed failed) {
                    forgetReturn(rider);
                    if (!rider.isOnline()) {
                        done.accept(failed);
                        return;
                    }
                    // 객실 자리가 막혔어도 버스는 다닌다: 객실 없이 정류장마다 옮기는 방식으로 태운다.
                    plugin.getLogger().warning("버스 객실 " + cabin.get().spot().id() + "(으)로 옮기지 못해 객실 없이 태웁니다: "
                            + failed.reason());
                } else {
                    inCabin[0] = true;
                }
                boarded[0] = true;
                done.accept(new TripFareService.Move.Moved());
            });
        };
        trips.ride(player, TransitMode.BUS, wait.from.id(), wait.destination, boardMover, outcome -> {
            if (waiting.get(player.getUniqueId()) == wait) {
                stopWaiting(player.getUniqueId());
            }
            if (!player.isOnline()) {
                return; // 객실로 옮긴 뒤 나갔으면 다음 접속 때 정류장으로 돌아간다
            }
            if (!boarded[0]) {
                messages.show(player, TripMessages.of(messages, outcome));
                events.record(player, TransitUse.EVENT_REFUSED, "bus_" + TransitUse.kind(outcome));
                return;
            }
            var ride = new Ride(player, new BusTrip(call.route(), call.leg(), wait.destination),
                    inCabin[0] ? call.route().cabin().orElseThrow() : null, wait.from, boardedAt, wait.bar);
            riding.put(player.getUniqueId(), ride);
            if (outcome instanceof TripOutcome.Arrived arrived) {
                messages.send(player, "transit-use.bus.boarded", "line", call.route().label(), "station",
                        arrived.to().name(), "fare", String.format("%,d", arrived.fare()));
            } else {
                messages.show(player, TripMessages.of(messages, outcome));
            }
            events.record(player, TransitUse.EVENT_RIDE, TransitMode.BUS.key());
        });
    }

    // --- 탑승 중 ---

    private void tickRide(Ride ride) {
        if (ride.moving) {
            return;
        }
        var current = config.get();
        if (left(ride, current)) {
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
            passStop(ride, stop, current);
        }
        var phase = ride.trip.phase(now());
        var next = name(current, ride.trip.nextStop());
        var total = 20F * (phase.stopped() ? ride.trip.route().stopSeconds() : ride.trip.route().moveSeconds());
        show(ride.player, ride.bar, phase.stopped() ? BossBar.Color.BLUE : BossBar.Color.YELLOW, phase.ticksLeft() / total,
                phase.stopped() ? "stopped-bar" : "moving-bar", ride.trip.route(), BusSchedule.seconds(phase.ticksLeft()));
        ride.player.sendActionBar(messages.get(
                "transit-use.bus." + (ride.trip.bell() ? "bell-action" : phase.stopped() ? "stopped-action" : "moving-action"),
                "current", name(current, ride.trip.currentStop()), "next", next, "station",
                name(current, ride.trip.destination())));
    }

    /** 내리지 않는 정류장에 섰다. */
    private void passStop(Ride ride, Station stop, TransitConfig current) {
        var player = ride.player;
        player.showTitle(Title.title(messages.get("transit-use.bus.stop-title", "station", stop.name()),
                messages.get("transit-use.bus.stop-subtitle"), ARRIVAL_TIMES));
        chime(player);
        if (ride.cabin != null) {
            ride.stop = stop;
            rememberReturn(player, stop);
            return;
        }
        ride.moving = true;
        mover.move(player, stop, current.searchRange(), moved -> {
            ride.moving = false;
            if (moved instanceof TripFareService.Move.Moved) {
                ride.stop = stop;
            } else if (player.isOnline()) {
                plugin.getLogger().warning("버스 승객을 정류장 " + stop.id() + "(으)로 옮기지 못했습니다: " + moved);
            }
        });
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
            if (!ride.trip.bell()) {
                ride.trip.toggleBell();
            }
            messages.send(player, "transit-use.bus.stop-blocked", "station", stop.name());
        });
    }

    /** 더 탈 수 없게 되었다: 마지막으로 선 정류장에 내린다. */
    private void putOff(Ride ride, String reason) {
        if (ride.cabin == null) {
            end(ride); // 이미 그 정류장에 있다
            messages.send(ride.player, "transit-use.bus.put-off." + reason, "station", ride.stop.name());
            return;
        }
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

    private boolean left(Ride ride, TransitConfig current) {
        return ride.cabin != null ? !near(ride.player, ride.cabin.spot(), ride.cabin.radius())
                : !near(ride.player, ride.stop, current.boardRadius() + LEAVE_MARGIN);
    }

    // --- 하차 ---

    /** 정차 중이면 내리고, 이동 중이면 하차 벨을 누르거나 취소한다. 기다리는 중이면 대기를 취소한다. */
    public void alightNext(Player player) {
        var wait = waiting.get(player.getUniqueId());
        if (wait != null && !wait.boarding) {
            stopWaiting(player.getUniqueId());
            messages.send(player, "transit-use.bus.cancel.requested");
            events.record(player, TransitUse.EVENT_CANCEL, "bus_requested");
            return;
        }
        var ride = riding.get(player.getUniqueId());
        if (ride == null || ride.moving) {
            messages.send(player, ride == null && wait == null ? "transit-use.bus.not-riding" : "transit-use.in-use");
            return;
        }
        if (ride.trip.canAlightNow(now())) {
            alight(ride, ride.stop);
            return;
        }
        boolean rung = ride.trip.toggleBell();
        messages.send(player, rung ? "transit-use.bus.bell-on" : "transit-use.bus.bell-off", "station",
                name(config.get(), rung ? ride.trip.nextStop() : ride.trip.destination()));
        chime(player);
    }

    /** 타고 있는 버스에서 내릴 정류장을 바꾼다. */
    public void redirect(Player player, String stopId) {
        var ride = riding.get(player.getUniqueId());
        if (ride == null || ride.moving) {
            messages.send(player, ride == null ? "transit-use.bus.not-riding" : "transit-use.in-use");
            return;
        }
        var id = stopId.toLowerCase(Locale.ROOT);
        if (ride.trip.canAlightNow(now()) && id.equals(ride.trip.currentStop())) {
            alight(ride, ride.stop);
        } else if (ride.trip.redirect(id)) {
            messages.send(player, "transit-use.bus.redirected", "station", name(config.get(), id));
        } else {
            messages.send(player, "transit-use.bus.cannot-redirect");
        }
    }

    /** 타고 있는 노선의 정류장 id (탭 완성). */
    public List<String> routeStops(Player player) {
        var ride = riding.get(player.getUniqueId());
        return ride == null ? List.of() : ride.trip.route().stops();
    }

    @EventHandler
    public void onSneak(PlayerToggleSneakEvent event) {
        var ride = riding.get(event.getPlayer().getUniqueId());
        if (event.isSneaking() && ride != null && !ride.moving) {
            alightNext(event.getPlayer());
        }
    }

    // --- 접속 종료·재접속 ---

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        var id = event.getPlayer().getUniqueId();
        waiting.remove(id);
        riding.remove(id); // 객실에 있었다면 돌아갈 정류장은 플레이어 데이터에 남아 있다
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
        waiting.values().forEach(wait -> wait.player.hideBossBar(wait.bar));
        riding.values().forEach(ride -> ride.player.hideBossBar(ride.bar));
        waiting.clear();
        riding.clear();
    }
}
