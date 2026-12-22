package kr.shkworld.shktown.service.transit;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.LongPredicate;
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
import kr.shkworld.shktown.core.transit.TripRecord;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.alpha.PlayEvents;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * 순환 버스의 승객 (TRANSIT-REQ-082~085). 버스 자체는 모두에게 같은 시간표({@link BusSchedule})일 뿐이고 승객이 없어도 돈다.
 * 여기서는 {@link BusBoarding}이 객실에 태운 사람만 다루며, 탄 사람이 없으면 아무 작업도 돌지 않는다.
 *
 * <p>하차벨을 누르면 다음 정류장에서, 프리미엄 이용자가 예약하면 그 정류장에서 내리고, 그 밖에는 종점에 정한 횟수만큼 도착할 때까지
 * 타고 있는다. 내리면 확보한 요금을 정산하고, 서버가 내려 주지 못하면 돌려준다.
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
    /** 결제를 쓸 수 없으면 null이고, 그때는 아무도 타지 못한다. */
    private final TripPayments payments;
    private final SafeTeleportMover mover;
    private final TransitReturns returns;
    private final PlayEvents events;
    private final Predicate<Player> premium;
    private final Map<UUID, Ride> riding = new HashMap<>();
    private BukkitTask task;

    /** 버스에 탄 사람. */
    private static final class Ride {
        final Player player;
        final TripRecord record;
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

        Ride(Player player, TripRecord record, BusTrip trip, BusRoute.Cabin cabin, Station stop, Location boardedAt) {
            this.player = player;
            this.record = record;
            this.trip = trip;
            this.cabin = cabin;
            this.stop = stop;
            this.boardedAt = boardedAt;
        }
    }

    public BusRides(JavaPlugin plugin, Messages messages, Supplier<TransitConfig> config,
                    Function<Player, Set<BlockedState>> activeStates, TripPayments payments, SafeTeleportMover mover,
                    TransitReturns returns, PlayEvents events, Predicate<Player> premium) {
        this.plugin = plugin;
        this.messages = messages;
        this.config = config;
        this.activeStates = activeStates;
        this.payments = payments;
        this.mover = mover;
        this.returns = returns;
        this.events = events;
        this.premium = premium;
    }

    // --- 조회 ---

    public boolean riding(Player player) {
        return riding.containsKey(player.getUniqueId());
    }

    /**
     * 이 정류장에 서는 순환 노선별로 다음 버스가 올 때까지, 서 있으면 떠날 때까지 남은 시간.
     *
     * @param enough 이 요금을 낼 수 있는가
     */
    List<TransitMenu.Arrival> arrivals(TransitConfig current, Station stop, LongPredicate enough) {
        long tick = now();
        return current.network().routesServing(stop.id()).stream().filter(BusRoute::scheduled).map(route -> {
            var schedule = new BusSchedule(route);
            var ticks = schedule.ticksUntil(tick, schedule.boardingLeg(tick, stop.id()));
            var fare = route.fare().or(current::busFare).map(OptionalLong::of).orElse(OptionalLong.empty());
            return new TransitMenu.Arrival(route, ticks == 0,
                    BusSchedule.seconds(ticks == 0 ? schedule.at(tick).ticksLeft() : ticks), fare,
                    fare.isPresent() && enough.test(fare.getAsLong()));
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
            long tick = now();
            var phase = ride.trip.phase(tick);
            var stops = stops(ride.trip.route());
            var etas = stops.stream().map(stop -> BusSchedule.seconds(phase.stopped() && stop.id().equals(ride.trip.currentStop())
                    ? phase.ticksLeft() : ride.trip.ticksUntil(tick, stop.id()))).toList();
            return new BusView(phase.stopped(), ride.trip.route(), ride.trip.currentStop(), ride.trip.nextStop(),
                    BusSchedule.seconds(phase.ticksLeft()), ride.trip.destination(), ride.trip.bell(), premium.test(player),
                    stops, etas, ride.trip.hubVisits(), ride.trip.lastLoop());
        });
    }

    private List<Station> stops(BusRoute route) {
        var network = config.get().network();
        return route.stops().stream().map(id -> network.station(TransitMode.BUS, id)).flatMap(Optional::stream).toList();
    }

    long now() {
        return plugin.getServer().getCurrentTick();
    }

    // --- 탑승 ---

    /** 객실로 옮긴 승객을 태운다. {@code boardedLeg}는 탄 버스가 서 있던 구간이다. */
    void start(Player player, TripRecord record, BusRoute route, Station stop, long boardedLeg, Location boardedAt) {
        var cabin = route.cabin().orElseThrow();
        riding.put(player.getUniqueId(),
                new Ride(player, record, new BusTrip(route, boardedLeg, config.get().hub()), cabin, stop, boardedAt));
        if (task == null) {
            task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 1, CHECK_TICKS);
        }
        messages.send(player, "transit-use.bus.boarded", "line", route.label(), "bell", bellHint(cabin));
        events.record(player, TransitUse.EVENT_RIDE, TransitMode.BUS.key());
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
        if (!near(ride.player.getLocation(), ride.cabin.spot(), ride.cabin.radius())) {
            // 걸어서 벗어났다. 지금 자리를 그대로 둔다. 다른 것이 옮긴 경우는 onTeleport가 먼저 처리한다.
            settle(ride, "", "left");
            messages.send(ride.player, "transit-use.bus.left");
            return;
        }
        if (activeStates.apply(ride.player).stream().anyMatch(state -> state.endsRide() && current.blocked().contains(state))) {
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
            ride.stop = stop;
            if (arrival.alight()) {
                alight(ride, stop, arrival.forced() ? "hub-limit" : "");
                return;
            }
            passStop(ride, stop, name(current, ride.trip.nextStop()));
            if (arrival.lastVisit()) {
                messages.send(ride.player, "transit-use.bus.last-loop", "station", stop.name());
            }
        }
        var phase = ride.trip.phase(now());
        var total = 20F * (phase.stopped() ? ride.trip.route().stopSeconds() : ride.trip.route().moveSeconds());
        show(ride.player, ride.bar, phase.stopped() ? BossBar.Color.BLUE : BossBar.Color.YELLOW, phase.ticksLeft() / total,
                phase.stopped() ? "stopped-bar" : "moving-bar", ride.trip.route(), BusSchedule.seconds(phase.ticksLeft()));
        var reserved = ride.trip.destination();
        ride.player.sendActionBar(reserved.isEmpty() ? messages.get(
                "transit-use.bus." + (ride.trip.bell() ? "bell-action" : phase.stopped() ? "stopped-action" : "moving-action"),
                "current", name(current, ride.trip.currentStop()), "next", name(current, ride.trip.nextStop()))
                : messages.get("transit-use.bus.reserved-action", "station", name(current, reserved), "seconds",
                        String.valueOf(BusSchedule.seconds(ride.trip.ticksUntil(now(), reserved)))));
    }

    /** 내리지 않는 정류장에 섰다. */
    private void passStop(Ride ride, Station stop, String next) {
        returns.remember(ride.player, stop);
        ride.player.showTitle(Title.title(messages.get("transit-use.bus.stop-title", "station", stop.name()),
                messages.get("transit-use.bus.stop-subtitle", "next", next), ARRIVAL_TIMES));
        chime(ride.player);
    }

    /** @param reason 이용 기록에 남길 사유. 스스로 내리면 빈 값 */
    private void alight(Ride ride, Station stop, String reason) {
        var player = ride.player;
        ride.moving = true;
        mover.move(player, stop, config.get().searchRange(), moved -> {
            ride.moving = false;
            if (riding.get(player.getUniqueId()) != ride) {
                return; // 그사이 접속을 끊었다
            }
            if (moved instanceof TripFareService.Move.Moved) {
                settle(ride, stop.id(), reason);
                messages.send(player, reason.isEmpty() ? "transit-use.bus.alighted" : "transit-use.bus.last-loop-ended",
                        "station", stop.name());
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
                messages.send(ride.player, "transit-use.bus.put-off." + reason, "station", ride.stop.name());
                if (reason.equals("blocked")) {
                    settle(ride, ride.stop.id(), reason);
                } else {
                    giveBack(ride, reason);
                }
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
                        messages.send(ride.player, "transit-use.bus.returned");
                        giveBack(ride, SafeTeleportMover.NO_SAFE_SPOT);
                    } // 실패하면 다음 정류장에서 다시 내린다
                }));
    }

    private void settle(Ride ride, String stopId, String reason) {
        end(ride);
        payments.settle(ride.record, stopId, reason);
    }

    /** 이용자 잘못 없이 내려 주지 못했다. */
    private void giveBack(Ride ride, String reason) {
        end(ride);
        payments.giveBack(ride.player, ride.record, TripRecord.State.FAILED, reason, "transit.refunded");
    }

    private void end(Ride ride) {
        riding.remove(ride.player.getUniqueId());
        ride.player.hideBossBar(ride.bar);
        returns.forget(ride.player);
    }

    // --- 하차 ---

    /** 하차벨. 정차 중이면 바로, 이동 중이면 다음 정류장에서 내리고 다시 누르면 꺼진다. */
    public void ring(Player player) {
        var ride = ready(player);
        if (ride == null) {
            return;
        }
        switch (ride.trip.ring(now())) {
            case NOW -> alight(ride, ride.stop, "");
            case ON -> messages.send(player, "transit-use.bus.bell-on", "station", name(config.get(), ride.trip.nextStop()));
            case OFF -> messages.send(player, "transit-use.bus.bell-off");
        }
    }

    /** 내릴 정류장을 예약한다 (프리미엄 하차, TRANSIT-REQ-060). 예약한 곳을 다시 고르면 취소한다. */
    public void reserve(Player player, String stopId) {
        var ride = ready(player);
        if (ride == null) {
            return;
        }
        var id = TransitNetwork.key(stopId);
        // 이미 예약한 곳의 취소는 프리미엄이 끝난 뒤에도 된다
        if (!id.equals(ride.trip.destination()) && !premium.test(player)) {
            messages.send(player, "transit-use.bus.premium-only");
            return;
        }
        if (!ride.trip.reserve(id)) {
            messages.send(player, "transit-use.bus.cannot-reserve");
            return;
        }
        messages.send(player, ride.trip.destination().isEmpty() ? "transit-use.bus.reserve-cancelled" : "transit-use.bus.reserved",
                "station", name(config.get(), id), "seconds",
                String.valueOf(BusSchedule.seconds(ride.trip.ticksUntil(now(), id))));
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
    /** 운영자나 다른 기능이 객실 밖으로 옮겼다: 지금 자리에 두고 요금을 돌려준다. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        var ride = riding.get(event.getPlayer().getUniqueId());
        if (ride != null && !ride.moving && !near(event.getTo(), ride.cabin.spot(), ride.cabin.radius())) {
            messages.send(ride.player, "transit-use.bus.left");
            giveBack(ride, "moved-away");
        }
    }

    @EventHandler
    public void onSneak(PlayerToggleSneakEvent event) {
        var ride = riding.get(event.getPlayer().getUniqueId());
        if (event.isSneaking() && ride != null && !ride.moving && ride.cabin.bells().isEmpty()) {
            ring(event.getPlayer());
        }
    }

    /** 타고 있다가 접속을 끊으면 정상 정산하고, 다음 접속 때 마지막으로 선 정류장으로 돌아간다 (TRANSIT-REQ-085). */
    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        var ride = riding.get(event.getPlayer().getUniqueId());
        if (ride == null || payments.stopping()) {
            return;
        }
        riding.remove(ride.player.getUniqueId());
        payments.settle(ride.record, ride.stop.id(), "quit");
    }

    // --- 공통 ---

    private static boolean near(Location at, Station station, double radius) {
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

    /** 플러그인이 꺼진다. 다시 켜지면 기동 복구가 정산하고 {@link TransitReturns}가 정류장으로 돌려놓는다. */
    void shutdown() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        riding.values().forEach(ride -> ride.player.hideBossBar(ride.bar));
        riding.clear();
    }
}
