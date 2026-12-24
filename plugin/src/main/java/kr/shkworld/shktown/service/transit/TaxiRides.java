package kr.shkworld.shktown.service.transit;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import kr.shkworld.shktown.core.transit.BlockedState;
import kr.shkworld.shktown.core.transit.BusSchedule;
import kr.shkworld.shktown.core.transit.RideWait;
import kr.shkworld.shktown.core.transit.RideWait.Cancel;
import kr.shkworld.shktown.core.transit.Station;
import kr.shkworld.shktown.core.transit.TaxiKind;
import kr.shkworld.shktown.core.transit.TaxiMenu;
import kr.shkworld.shktown.core.transit.TaxiScene;
import kr.shkworld.shktown.core.transit.TaxiSlots;
import kr.shkworld.shktown.core.transit.TransitConfig;
import kr.shkworld.shktown.core.transit.TransitMenu;
import kr.shkworld.shktown.core.transit.TransitOptions;
import kr.shkworld.shktown.core.transit.TripRecord;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.alpha.PlayEvents;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * 부른 택시: 칸을 잡고 요금을 확보한 뒤 호출 대기를 거쳐 내부 칸에 태우고, 거리만큼 시간이 지나면 목적지로 옮긴다
 * (TRANSIT-REQ-088~092). 타기 전에 그만두거나 서버가 옮기지 못하면 전액 돌려주고 재사용 대기가 없다. 탄 뒤 접속을 끊으면 요금을
 * 돌려주지 않고 다음 접속 때 출발지로 보낸다. 부를 수 있는지는 {@link TaxiDesk}가 확인한다. 뒷좌석 연출을 켜면 지은 칸 대신
 * {@link TaxiScenes}의 좌석에 앉힌다.
 */
public final class TaxiRides implements Listener {
    private static final int CHECK_TICKS = 2;
    /** 배정한 칸에서 이만큼(블록) 벗어나면 다시 칸으로 옮긴다. */
    private static final double CELL_RANGE = 5;
    /** 이보다 멀면 관리자나 다른 기능이 옮긴 것으로 보고 이용을 끝낸다. */
    private static final double GONE_RANGE = 64;
    /** 좌석이나 모델이 사라졌을 때 한 번의 이용에서 다시 앉히는 횟수. 넘으면 요금을 돌려주고 끝낸다. */
    private static final int RESEATS = 3;

    private final JavaPlugin plugin;
    private final Messages messages;
    private final Supplier<TransitConfig> config;
    private final Function<Player, Set<BlockedState>> activeStates;
    private final TripPayments payments;
    private final SafeTeleportMover mover;
    private final TransitReturns returns;
    private final TaxiScenes scenes;
    private final PlayEvents events;
    private final TaxiSlots slots = new TaxiSlots();
    private final Map<UUID, Ride> rides = new HashMap<>();
    private final Map<TaxiKind, NamespacedKey> usedKeys;
    private BukkitTask task;

    private static final class Ride {
        final Player player;
        final TaxiKind kind;
        final TripRecord trip;
        final Station from;
        final Station to;
        final Station cell;
        final RideWait wait;
        final int rideTicks;
        /** 부를 때의 뒷좌석 연출. 없으면 지은 칸에 탄다. */
        final Optional<TaxiScene> scene;
        /** 밤 모델을 쓰는가. 탈 때 정한다. */
        boolean night;
        int reseats;
        /** 탈 틱. 요금을 확보하면 정한다. */
        long boardAt;
        /** 도착할 틱. 타면 정한다. */
        long arriveAt;
        /** 옮기는 중이다. 이때는 취소할 수 없다. */
        boolean moving;

        Ride(Player player, TaxiKind kind, TripRecord trip, Station from, Station to, Station cell, RideWait wait, int rideTicks,
             Optional<TaxiScene> scene) {
            this.player = player;
            this.kind = kind;
            this.trip = trip;
            this.from = from;
            this.to = to;
            this.cell = cell;
            this.wait = wait;
            this.rideTicks = rideTicks;
            this.scene = scene;
        }

        boolean boarded() {
            return arriveAt > 0;
        }

        String label() {
            return trip.kind().label();
        }
    }

    public TaxiRides(JavaPlugin plugin, Messages messages, Supplier<TransitConfig> config,
                     Function<Player, Set<BlockedState>> activeStates, TripPayments payments, SafeTeleportMover mover,
                     TransitReturns returns, TaxiScenes scenes, PlayEvents events) {
        this.plugin = plugin;
        this.messages = messages;
        this.config = config;
        this.activeStates = activeStates;
        this.payments = payments;
        this.mover = mover;
        this.returns = returns;
        this.scenes = scenes;
        this.events = events;
        // 일반 택시의 키는 종류가 하나이던 때부터 쓰던 이름이다
        this.usedKeys = Map.of(TaxiKind.NORMAL, new NamespacedKey(plugin, "transit_taxi_used"),
                TaxiKind.VIP, new NamespacedKey(plugin, "transit_taxi_vip_used"));
    }

    // --- 조회 ---

    boolean available() {
        return payments.available();
    }

    boolean riding(Player player) {
        return rides.containsKey(player.getUniqueId());
    }

    /** 타고 있는가 (부르고 기다리는 동안은 아니다). */
    boolean boarded(Player player) {
        var ride = rides.get(player.getUniqueId());
        return ride != null && ride.boarded();
    }

    Optional<TaxiMenu.Call> call(Player player) {
        return Optional.ofNullable(rides.get(player.getUniqueId())).map(ride -> {
            var current = config.get();
            long left = ride.boarded() ? ride.arriveAt - now()
                    : ride.boardAt > 0 ? ride.boardAt - now() : current.taxi().waitSeconds() * 20L;
            return new TaxiMenu.Call(ride.kind, ride.to, ride.boarded(), BusSchedule.seconds(Math.max(0, left)));
        });
    }

    public int free(TaxiKind kind) {
        return slots.free(kind, config.get().taxi().plan(kind).cells());
    }

    /** 지금 칸을 쓰는 사람과 이용 번호 (운영자 확인용). */
    public List<String> describe() {
        return rides.values().stream().map(ride -> ride.trip.cell() + " " + ride.player.getName() + " " + ride.label() + " "
                + (ride.boarded() ? "탑승" : "대기") + " > " + ride.to.id() + " " + ride.trip.id()).sorted().toList();
    }

    /** 이 종류를 다시 부를 수 있을 때까지 남은 초. */
    int cooldown(Player player, TaxiKind kind) {
        var used = player.getPersistentDataContainer().get(usedKeys.get(kind), PersistentDataType.LONG);
        return used == null ? 0 : TransitUse.secondsLeft(used, config.get().taxi().plan(kind).cooldownSeconds());
    }

    /** 이 종류를 다시 부를 수 있게 되면 알린다. */
    public ReadyNotices.Cooldown readyNotice(TaxiKind kind) {
        return new ReadyNotices.Cooldown(player -> cooldown(player, kind),
                player -> messages.tell(player, "transit-use.taxi.ready", "kind", TripRecord.Kind.of(kind).label()));
    }

    private void used(Ride ride) {
        ride.player.getPersistentDataContainer().set(usedKeys.get(ride.kind), PersistentDataType.LONG, System.currentTimeMillis());
    }

    private long now() {
        return plugin.getServer().getCurrentTick();
    }

    // --- 호출 ---

    /** @return 남은 칸이 없으면 false. 이때는 결제하지 않는다 */
    boolean request(Player player, TaxiKind kind, Station from, TransitOptions.Option option) {
        var rules = config.get().taxi();
        var distance = (int) Math.round(option.distance().orElse(0));
        var trip = TripRecord.requested(UUID.randomUUID(), TripRecord.Kind.of(kind), player.getUniqueId(), player.getName(), "",
                from.id(), option.station().id(), "", distance, option.fare().orElseThrow(), System.currentTimeMillis());
        var slot = slots.take(player.getUniqueId(), kind, rules.plan(kind).cells());
        if (slot.isEmpty()) {
            payments.record(trip.refused("no-vacancy"));
            events.record(player, TransitUse.EVENT_REFUSED, "taxi_full");
            return false;
        }
        trip = trip.withCell(slot.get().cell().id());
        var wait = kind == TaxiKind.VIP ? new RideWait(TransitUse.spot(player), RideWait.STILL)
                : new RideWait(new RideWait.Spot(from.world(), from.x(), from.y(), from.z()), rules.standRadius());
        var ride = new Ride(player, kind, trip, from, option.station(), slot.get().cell(), wait, option.seconds().orElseThrow() * 20,
                rules.scene());
        rides.put(player.getUniqueId(), ride);
        if (task == null) {
            task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 1, CHECK_TICKS);
        }
        payments.reserve(trip, reserved -> {
            if (rides.get(player.getUniqueId()) != ride) {
                return; // 그사이 취소했다. 받은 요금은 취소가 돌려준다
            }
            if (reserved instanceof TripEscrowService.Reserved.Paid) {
                ride.boardAt = Math.max(1, now() + rules.waitSeconds() * 20L);
                messages.send(player, "transit-use.taxi.reserved", "seconds", String.valueOf(rules.waitSeconds()));
                return;
            }
            end(ride);
            messages.show(player, TripMessages.notReserved(messages, reserved, ride.trip.fare()));
            events.record(player, TransitUse.EVENT_REFUSED, "taxi_" + reserved.getClass().getSimpleName().toLowerCase(Locale.ROOT));
        });
        return true;
    }

    /** 부른 택시를 취소한다. 탄 뒤에는 취소할 수 없다. */
    void cancel(Player player) {
        var ride = rides.get(player.getUniqueId());
        if (ride == null) {
            messages.send(player, "transit-use.taxi.not-called");
        } else if (ride.boarded() || ride.moving) {
            messages.send(player, "transit-use.taxi.cannot-cancel");
        } else {
            cancel(ride, Cancel.CHOSEN);
        }
    }

    private void cancel(Ride ride, Cancel reason) {
        end(ride);
        payments.giveBack(ride.player, ride.trip, TripRecord.State.CANCELLED, reason.key(), "transit-use.taxi.cancel." + reason.key());
        events.record(ride.player, TransitUse.EVENT_CANCEL, "taxi_" + reason.key());
    }

    private void end(Ride ride) {
        rides.remove(ride.player.getUniqueId());
        slots.release(ride.player.getUniqueId());
        scenes.release(ride.player);
    }

    // --- 진행 ---

    private void tick() {
        List.copyOf(rides.values()).stream().filter(ride -> !ride.moving).forEach(ride -> {
            if (ride.boarded()) {
                tickRide(ride);
            } else {
                tickWait(ride);
            }
        });
        if (rides.isEmpty()) {
            task.cancel();
            task = null;
        }
    }

    private void tickWait(Ride ride) {
        var current = config.get();
        var cancelled = ride.wait.check(TransitUse.spot(ride.player),
                activeStates.apply(ride.player).stream().anyMatch(current.blocked()::contains));
        if (cancelled.isPresent()) {
            cancel(ride, cancelled.get());
        } else if (ride.boardAt > 0 && now() >= ride.boardAt) {
            board(ride);
        } else if (ride.boardAt > 0) {
            darkenBefore(ride, ride.boardAt);
            ride.player.sendActionBar(messages.get("transit-use.taxi.waiting", "seconds",
                    String.valueOf(BusSchedule.seconds(ride.boardAt - now()))));
        }
    }

    /** 옮기기 직전에 화면을 어둡게 한다. 이동 시간은 늘어나지 않는다. */
    private void darkenBefore(Ride ride, long moveAt) {
        ride.scene.filter(scene -> moveAt - now() <= scene.fade().ticks()).ifPresent(scene -> scenes.darken(ride.player, scene));
    }

    /** 뒷좌석이나 지은 칸으로 옮긴다. */
    private void enter(Ride ride, Consumer<TripFareService.Move> done) {
        ride.moving = true;
        ride.scene.ifPresentOrElse(scene -> scenes.board(ride.player, ride.cell, scene, ride.night, done),
                () -> mover.move(ride.player, ride.cell, config.get().searchRange(), done));
    }

    private void board(Ride ride) {
        returns.remember(ride.player, ride.from);
        ride.night = ride.scene.isPresent() && ride.scene.get().night().at(ride.player.getWorld().getTime());
        enter(ride, moved -> {
            if (rides.get(ride.player.getUniqueId()) != ride) {
                return; // 그사이 접속을 끊었다
            }
            ride.moving = false;
            if (moved instanceof TripFareService.Move.Failed failed) {
                fail(ride, failed.reason());
                return;
            }
            ride.arriveAt = now() + ride.rideTicks;
            payments.boarded(ride.trip);
        });
    }

    private void tickRide(Ride ride) {
        var player = ride.player;
        var current = config.get();
        double away = away(player, ride.cell);
        if (away > GONE_RANGE) {
            // 스스로는 이만큼 나갈 수 없다(걸어 나가면 되돌리고 이동 수단은 막는다). 다른 것이 옮긴 것이므로 지금 자리에 두고 돌려준다.
            end(ride);
            returns.forget(player);
            messages.tell(player, "transit-use.taxi.left");
            payments.giveBack(player, ride.trip, TripRecord.State.FAILED, "moved-away", "transit.refunded");
            events.record(player, TransitUse.EVENT_REFUSED, "taxi_failed");
            return;
        }
        if (activeStates.apply(player).stream().anyMatch(state -> state.endsRide() && current.blocked().contains(state))) {
            fail(ride, "blocked");
            return;
        }
        if (now() >= ride.arriveAt) {
            arrive(ride);
            return;
        }
        if (ride.scene.isPresent() ? !scenes.seated(player) : away > CELL_RANGE) {
            putBack(ride);
            return;
        }
        darkenBefore(ride, ride.arriveAt);
        player.sendActionBar(messages.get("transit-use.taxi.riding", "station", ride.to.name(), "seconds",
                String.valueOf(BusSchedule.seconds(ride.arriveAt - now()))));
    }

    /** 칸으로 되돌린다. 뒷좌석은 바닥이 없으므로 다시 앉히지 못하면 떨어지지 않게 이용을 끝낸다. */
    private void putBack(Ride ride) {
        if (ride.scene.isPresent() && ++ride.reseats > RESEATS) {
            fail(ride, TaxiScenes.SEAT_REFUSED);
            return;
        }
        enter(ride, moved -> {
            if (rides.get(ride.player.getUniqueId()) != ride) {
                return;
            }
            ride.moving = false;
            if (ride.scene.isPresent() && moved instanceof TripFareService.Move.Failed failed) {
                fail(ride, failed.reason());
            }
        });
    }

    private static double away(Player player, Station cell) {
        var at = player.getLocation();
        return at.getWorld().getName().equals(cell.world())
                ? Math.sqrt(Math.pow(at.getX() - cell.x(), 2) + Math.pow(at.getY() - cell.y(), 2) + Math.pow(at.getZ() - cell.z(), 2))
                : Double.POSITIVE_INFINITY;
    }

    private void arrive(Ride ride) {
        var player = ride.player;
        ride.moving = true;
        mover.move(player, ride.to, config.get().searchRange(), moved -> {
            if (rides.get(player.getUniqueId()) != ride) {
                return;
            }
            if (moved instanceof TripFareService.Move.Failed failed) {
                fail(ride, failed.reason());
                return;
            }
            end(ride);
            returns.forget(player);
            used(ride);
            payments.settle(ride.trip, ride.to.id(), "arrived");
            int cooldown = cooldown(player, ride.kind);
            messages.tell(player, cooldown > 0 ? "transit-use.taxi.arrived" : "transit-use.taxi.arrived-free", "station",
                    ride.to.name(), "kind", ride.label(), "time", TransitMenu.duration(cooldown));
            events.record(player, TransitUse.EVENT_RIDE, "taxi_" + ride.kind.key());
        });
    }

    /** 끝까지 태우지 못했다: 요금을 돌려주고 출발지로 보낸다. 재사용 대기는 없다. */
    private void fail(Ride ride, String reason) {
        plugin.getLogger().warning("[교통] 택시 이동을 끝내지 못해 요금을 돌려줍니다: " + ride.trip.id() + " " + ride.player.getName() + " " + reason);
        // 뒷좌석에 앉히지 못했으면 아직 타지 않았어도 이미 하늘에 있다
        boolean inside = ride.boarded() || ride.scene.isPresent() && away(ride.player, ride.cell) <= GONE_RANGE;
        end(ride);
        if (inside) {
            returns.bringBack(ride.player, ride.from, "transit-use.taxi.returned");
        } else {
            returns.forget(ride.player); // 아직 출발지에 있다
        }
        payments.giveBack(ride.player, ride.trip, TripRecord.State.FAILED, reason, "transit.refunded");
        events.record(ride.player, TransitUse.EVENT_REFUSED, "taxi_failed");
    }

    // --- 피격과 접속 종료 ---

    /** 굶주림처럼 맞은 것이 아닌 피해는 호출을 끊지 않는다. 가상 체력이 HIGHEST에서 피해를 0으로 바꾸므로 그 전에 본다. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent event) {
        var ride = rides.get(event.getEntity().getUniqueId());
        if (ride != null && !ride.boarded() && !ride.moving) {
            cancel(ride, Cancel.DAMAGED);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        var ride = rides.get(event.getPlayer().getUniqueId());
        if (ride == null || payments.stopping()) {
            return;
        }
        if (!ride.boarded()) {
            cancel(ride, Cancel.QUIT);
            return;
        }
        end(ride); // 출발지는 탈 때 남겨 두었고 다음 접속 때 그리로 보낸다
        used(ride);
        payments.settle(ride.trip, "", Cancel.QUIT.key());
        events.record(ride.player, TransitUse.EVENT_CANCEL, "taxi_quit");
    }

    void shutdown() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        rides.clear(); // 확보한 요금은 기동 복구가 돌려주고, 타고 있던 사람은 다음 접속 때 출발지로 간다
        slots.clear();
        scenes.shutdown();
    }
}
