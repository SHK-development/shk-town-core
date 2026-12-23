package kr.shkworld.shktown.service.transit;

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
import kr.shkworld.shktown.core.transit.BusWait;
import kr.shkworld.shktown.core.transit.RideWait;
import kr.shkworld.shktown.core.transit.RideWait.Cancel;
import kr.shkworld.shktown.core.transit.Station;
import kr.shkworld.shktown.core.transit.TransitConfig;
import kr.shkworld.shktown.core.transit.TripDecision;
import kr.shkworld.shktown.core.transit.TripRecord;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.alpha.PlayEvents;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * 순환 버스의 탑승 신청과 대기 (TRANSIT-REQ-083). 신청하면 요금을 확보하고, 버스가 서 있으면 바로, 아니면 다음 버스가 올 때까지
 * 기다렸다가 객실로 옮겨 {@link BusRides}에 넘긴다. 정류장 화면은 예약한 뒤에도 열어 둘 수 있고, 태우거나 취소할 때 닫는다. 기다리는 동안 움직이거나 맞거나 웅크리거나 접속을 끊으면 요금을 모두 돌려준다.
 */
public final class BusBoarding implements Listener {
    private static final int CHECK_TICKS = 2;

    private final JavaPlugin plugin;
    private final Messages messages;
    private final Supplier<TransitConfig> config;
    private final Function<Player, Set<BlockedState>> activeStates;
    private final TripPayments payments;
    private final SafeTeleportMover mover;
    private final TransitReturns returns;
    private final BusRides rides;
    private final PlayEvents events;
    private final StopScreen screen;
    private final Map<UUID, Waiting> waiting = new HashMap<>();
    private BukkitTask task;

    private static final class Waiting {
        final Player player;
        final TripRecord trip;
        final BusRoute route;
        final Station stop;
        final RideWait wait;
        boolean paid;
        /** 객실로 옮기는 중이다. 이제 취소할 수 없다. */
        boolean boarding;

        Waiting(Player player, TripRecord trip, BusRoute route, Station stop, RideWait wait) {
            this.player = player;
            this.trip = trip;
            this.route = route;
            this.stop = stop;
            this.wait = wait;
        }
    }

    public BusBoarding(JavaPlugin plugin, Messages messages, Supplier<TransitConfig> config,
                       Function<Player, Set<BlockedState>> activeStates, TripPayments payments, SafeTeleportMover mover,
                       TransitReturns returns, BusRides rides, PlayEvents events, StopScreen screen) {
        this.plugin = plugin;
        this.messages = messages;
        this.config = config;
        this.activeStates = activeStates;
        this.payments = payments;
        this.mover = mover;
        this.returns = returns;
        this.rides = rides;
        this.events = events;
        this.screen = screen;
    }

    boolean waiting(Player player) {
        return waiting.containsKey(player.getUniqueId());
    }

    /** 화면에 보일 예약. 기다리지 않으면 비어 있다. */
    Optional<BusWait> view(Player player) {
        return Optional.ofNullable(waiting.get(player.getUniqueId()))
                .map(wait -> new BusWait(wait.route, wait.boarding, secondsLeft(wait), wait.trip.fare()));
    }

    /** 화면이나 명령으로 예약을 취소한다. */
    void cancel(Player player) {
        var wait = waiting.get(player.getUniqueId());
        if (wait == null || wait.boarding) {
            messages.send(player, wait == null ? "transit-use.bus.not-waiting" : "transit-use.in-use");
            return;
        }
        cancel(wait, Cancel.CHOSEN);
    }

    private int secondsLeft(Waiting wait) {
        var schedule = new BusSchedule(wait.route);
        long now = rides.now();
        return BusSchedule.seconds(schedule.ticksUntil(now, schedule.boardingLeg(now, wait.stop.id())));
    }

    /** 정류장에서 노선을 골라 탑승을 신청한다. 자격과 잔액은 부르는 쪽({@link TransitUse#board})이 확인한다. */
    void request(Player player, BusRoute route, TripDecision.Accepted accepted) {
        var stop = accepted.from();
        var trip = TripRecord.requested(UUID.randomUUID(), TripRecord.Kind.BUS, player.getUniqueId(), player.getName(), route.id(),
                stop.id(), "", "", 0, accepted.fare(), System.currentTimeMillis());
        var wait = new Waiting(player, trip, route, stop, new RideWait(TransitUse.spot(player), RideWait.STILL));
        waiting.put(player.getUniqueId(), wait);
        screen.redraw(player);
        if (task == null) {
            task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 1, CHECK_TICKS);
        }
        payments.reserve(trip, reserved -> {
            if (waiting.get(player.getUniqueId()) != wait) {
                return; // 그사이 취소했다. 받은 요금은 취소가 돌려준다
            }
            if (reserved instanceof TripEscrowService.Reserved.Paid) {
                wait.paid = true;
                return;
            }
            waiting.remove(player.getUniqueId());
            screen.redraw(player);
            messages.show(player, TripMessages.notReserved(messages, reserved, trip.fare()));
            events.record(player, TransitUse.EVENT_REFUSED, "bus_" + reserved.getClass().getSimpleName().toLowerCase(Locale.ROOT));
        });
    }

    private void tick() {
        List.copyOf(waiting.values()).forEach(this::check);
        if (waiting.isEmpty()) {
            task.cancel();
            task = null;
        }
    }

    private void check(Waiting wait) {
        if (wait.boarding) {
            return;
        }
        var current = config.get();
        var cancelled = wait.wait.check(TransitUse.spot(wait.player),
                activeStates.apply(wait.player).stream().anyMatch(current.blocked()::contains));
        if (cancelled.isPresent()) {
            cancel(wait, cancelled.get());
            return;
        }
        if (!current.network().route(wait.route.id()).equals(Optional.of(wait.route))) {
            waiting.remove(wait.player.getUniqueId());
            screen.close(wait.player);
            payments.giveBack(wait.player, wait.trip, TripRecord.State.FAILED, "route-changed", "transit.move-failed");
            return;
        }
        if (wait.paid && rides.stoppedAt(wait.route, wait.stop.id())) {
            board(wait);
            return;
        }
        wait.player.sendActionBar(messages.get("transit-use.bus.waiting", "seconds", String.valueOf(secondsLeft(wait))));
    }

    private void board(Waiting wait) {
        var player = wait.player;
        var leg = new BusSchedule(wait.route).at(rides.now()).leg();
        var boardedAt = player.getLocation();
        wait.boarding = true;
        screen.close(player);
        returns.remember(player, wait.stop);
        mover.move(player, wait.route.cabin().orElseThrow().spot(), config.get().searchRange(), moved -> {
            waiting.remove(player.getUniqueId());
            if (moved instanceof TripFareService.Move.Failed failed) {
                returns.forget(player);
                plugin.getLogger().warning("버스 객실로 옮기지 못했습니다: " + wait.route.id() + " " + failed.reason());
                payments.giveBack(player, wait.trip, TripRecord.State.FAILED, failed.reason(), "transit.move-failed");
                return;
            }
            payments.boarded(wait.trip);
            if (player.isOnline()) {
                rides.start(player, wait.trip, wait.route, wait.stop, leg, boardedAt);
            } else if (!payments.stopping()) {
                payments.settle(wait.trip, wait.stop.id(), Cancel.QUIT.key());
            }
        });
    }

    private void cancel(Waiting wait, Cancel reason) {
        waiting.remove(wait.player.getUniqueId());
        screen.close(wait.player);
        payments.giveBack(wait.player, wait.trip, TripRecord.State.CANCELLED, reason.key(),
                "transit-use.bus.wait-cancel." + reason.key());
        events.record(wait.player, TransitUse.EVENT_CANCEL, "bus_" + reason.key());
    }

    private void cancelIfWaiting(Player player, Cancel reason) {
        var wait = waiting.get(player.getUniqueId());
        if (wait != null && !wait.boarding) {
            cancel(wait, reason);
        }
    }

    @EventHandler
    public void onSneak(PlayerToggleSneakEvent event) {
        if (event.isSneaking()) {
            cancelIfWaiting(event.getPlayer(), Cancel.SNEAK);
        }
    }

    /** 굶주림처럼 맞은 것이 아닌 피해는 대기를 끊지 않는다. 가상 체력이 HIGHEST에서 피해를 0으로 바꾸므로 그 전에 본다. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent event) {
        if (event.getEntity() instanceof Player player) {
            cancelIfWaiting(player, Cancel.DAMAGED);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        if (!payments.stopping()) {
            cancelIfWaiting(event.getPlayer(), Cancel.QUIT);
        }
    }

    void shutdown() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        waiting.clear(); // 확보한 요금은 기동 복구가 돌려준다
    }
}
