package kr.shkworld.shktown.service.transit;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import kr.shkworld.shktown.core.transit.BlockedState;
import kr.shkworld.shktown.core.transit.TrainClock;
import kr.shkworld.shktown.core.transit.TrainLine;
import kr.shkworld.shktown.core.transit.TrainMenu;
import kr.shkworld.shktown.core.transit.TransitConfig;
import kr.shkworld.shktown.core.transit.TransitMenu;
import kr.shkworld.shktown.core.transit.TripPolicy;
import kr.shkworld.shktown.core.transit.TripRecord;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.alpha.PlayEvents;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * 기차 탑승 (TRANSIT-REQ-094·095). 개찰구를 우클릭하면 표 한 장을 쓰고 대기 구역으로 가며, 정해진 시각에 상대편 역으로 옮긴다.
 *
 * <p>쓴 표는 플레이어 데이터에 이용 번호로 남긴다. 표를 돌려주거나 도착하면 같은 틱에 지우므로, 서버가 언제 꺼져도 표는 없어지거나
 * 두 번 나오지 않는다. 접속할 때 번호가 남아 있으면 이용 기록의 결과대로 처리한다.
 */
public final class TrainRides implements Listener {
    private static final int CHECK_TICKS = 5;

    private final JavaPlugin plugin;
    private final Messages messages;
    private final Supplier<TransitConfig> config;
    private final Function<Player, Set<BlockedState>> activeStates;
    private final TripPayments payments;
    private final SafeTeleportMover mover;
    private final TransitReturns returns;
    private final PlayEvents events;
    private final Map<UUID, Ride> rides = new HashMap<>();
    private final NamespacedKey tripKey;
    private final NamespacedKey arrivedKey;
    private BukkitTask task;

    private static final class Ride {
        final Player player;
        final TripRecord trip;
        final TrainLine.End from;
        /** 출발 시각(ms). 대기 구역에 들어가면 정한다. */
        long departure;
        /** 옮기는 중이다. 이때는 취소할 수 없다. */
        boolean moving = true;

        Ride(Player player, TripRecord trip, TrainLine.End from) {
            this.player = player;
            this.trip = trip;
            this.from = from;
        }
    }

    public TrainRides(JavaPlugin plugin, Messages messages, Supplier<TransitConfig> config,
                      Function<Player, Set<BlockedState>> activeStates, TripPayments payments, SafeTeleportMover mover,
                      TransitReturns returns, PlayEvents events) {
        this.plugin = plugin;
        this.messages = messages;
        this.config = config;
        this.activeStates = activeStates;
        this.payments = payments;
        this.mover = mover;
        this.returns = returns;
        this.events = events;
        this.tripKey = new NamespacedKey(plugin, "transit_train_trip");
        this.arrivedKey = new NamespacedKey(plugin, "transit_train_used");
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getOnlinePlayers().forEach(this::resume);
    }

    /** 표를 쓰고 출발을 기다리는 중인가 (접속 뒤 처리를 기다릴 때도 포함). */
    boolean riding(Player player) {
        return rides.containsKey(player.getUniqueId()) || player.getPersistentDataContainer().has(tripKey);
    }

    Optional<TrainMenu.Waiting> waiting(Player player) {
        var ride = rides.get(player.getUniqueId());
        if (ride == null || ride.departure == 0) {
            return Optional.empty();
        }
        return Optional.of(new TrainMenu.Waiting(name(ride.trip.toId()),
                TrainClock.secondsUntil(ride.departure, System.currentTimeMillis())));
    }

    // --- 탑승 ---

    /** 개찰구를 우클릭했다. 다른 교통을 이용하는지는 부르는 쪽이 확인한다. */
    void board(Player player, Block gate) {
        var current = config.get();
        var line = current.train();
        var from = line.gateAt(gate.getWorld().getName(), gate.getX(), gate.getY(), gate.getZ()).orElseThrow();
        var to = line.other(from);
        if (to.isEmpty()) {
            refuse(player, "closed", "transit-use.train.closed");
            return;
        }
        if (!payments.available()) {
            refuse(player, "unavailable", "transit.unavailable");
            return;
        }
        var blocked = new TripPolicy(current).blocked(activeStates.apply(player));
        if (blocked.isPresent()) {
            messages.show(player, TripMessages.of(messages, new TripOutcome.Refused(blocked.get().reason(), blocked.get().state(), 0)));
            events.record(player, TransitUse.EVENT_REFUSED, "train_" + blocked.get().state().key());
            return;
        }
        int cooldown = cooldown(player);
        if (cooldown > 0) {
            messages.send(player, "transit-use.train.cooldown", "time", TransitMenu.duration(cooldown));
            events.record(player, TransitUse.EVENT_REFUSED, "train_cooldown");
            return;
        }
        var ticket = line.ticket().item();
        if (!CustomItems.has(player, Map.of(ticket, 1))) {
            refuse(player, "no_ticket", "transit-use.train.no-ticket");
            return;
        }
        CustomItems.take(player, Map.of(ticket, 1));
        var trip = TripRecord.requested(UUID.randomUUID(), TripRecord.Kind.TRAIN, player.getUniqueId(), player.getName(), "",
                from.id(), to.get().id(), "", 0, 0, System.currentTimeMillis()).withTickets(1);
        player.getPersistentDataContainer().set(tripKey, PersistentDataType.STRING, trip.id() + ";" + TransitReturns.format(from.platform()));
        player.saveData();
        var ride = new Ride(player, trip, from);
        rides.put(player.getUniqueId(), ride);
        payments.record(trip, recorded -> {
            if (rides.get(player.getUniqueId()) != ride) {
                return; // 그사이 나갔다. 다음 접속 때 기록을 보고 처리한다
            }
            if (!recorded) {
                giveBack(ride, "not-recorded");
                return;
            }
            enter(ride);
        });
    }

    private void enter(Ride ride) {
        mover.move(ride.player, ride.from.hall(), config.get().searchRange(), moved -> {
            if (rides.get(ride.player.getUniqueId()) != ride) {
                return;
            }
            if (moved instanceof TripFareService.Move.Failed failed) {
                giveBack(ride, failed.reason());
                return;
            }
            payments.boarded(ride.trip);
            ride.departure = new TrainClock(config.get().train().intervalSeconds()).nextDeparture(System.currentTimeMillis());
            ride.moving = false;
            messages.tell(ride.player, "transit-use.train.boarded", "station", name(ride.trip.toId()), "seconds",
                    String.valueOf(TrainClock.secondsUntil(ride.departure, System.currentTimeMillis())));
            if (task == null) {
                task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, CHECK_TICKS, CHECK_TICKS);
            }
        });
    }

    private void tick() {
        List.copyOf(rides.values()).stream().filter(ride -> !ride.moving).forEach(this::check);
        if (rides.isEmpty()) {
            task.cancel();
            task = null;
        }
    }

    private void check(Ride ride) {
        var player = ride.player;
        var current = config.get();
        if (activeStates.apply(player).stream().anyMatch(state -> state.endsRide() && current.blocked().contains(state))) {
            giveBack(ride, "blocked");
            return;
        }
        long now = System.currentTimeMillis();
        if (now >= ride.departure) {
            depart(ride, current);
            return;
        }
        var at = player.getLocation();
        if (!ride.from.waiting(at.getWorld().getName(), at.getX(), at.getY(), at.getZ())) {
            ride.moving = true;
            mover.move(player, ride.from.hall(), current.searchRange(), moved -> ride.moving = false);
            player.sendActionBar(messages.get("transit-use.train.stay"));
            return;
        }
        player.sendActionBar(messages.get("transit-use.train.waiting", "seconds",
                String.valueOf(TrainClock.secondsUntil(ride.departure, now))));
    }

    private void depart(Ride ride, TransitConfig current) {
        var player = ride.player;
        var to = current.train().end(ride.trip.toId());
        if (to.isEmpty()) {
            giveBack(ride, "line-changed");
            return;
        }
        ride.moving = true;
        mover.move(player, to.get().arrive(), current.searchRange(), moved -> {
            if (rides.get(player.getUniqueId()) != ride) {
                return;
            }
            if (moved instanceof TripFareService.Move.Failed failed) {
                giveBack(ride, failed.reason());
                return;
            }
            rides.remove(player.getUniqueId());
            arrived(player, System.currentTimeMillis());
            player.saveData();
            payments.close(ride.trip, TripRecord.State.COMPLETED, "arrived");
            messages.tell(player, "transit-use.train.arrived", "station", to.get().name(), "time",
                    TransitMenu.duration(current.train().cooldownSeconds()));
            events.record(player, TransitUse.EVENT_RIDE, "train");
        });
    }

    private void arrived(Player player, long at) {
        player.getPersistentDataContainer().remove(tripKey);
        player.getPersistentDataContainer().set(arrivedKey, PersistentDataType.LONG, at);
    }

    /** 서버가 태우지 못했다: 표를 돌려주고 승강장으로 보낸다. 재사용 대기는 없다. */
    private void giveBack(Ride ride, String reason) {
        rides.remove(ride.player.getUniqueId());
        plugin.getLogger().warning("[교통] 기차 이동을 끝내지 못해 표를 돌려줍니다: " + ride.trip.id() + " " + ride.player.getName() + " " + reason);
        boolean returned = returnTicket(ride.player);
        returns.bringBack(ride.player, ride.from.platform(), returned ? "transit-use.train.refunded" : "transit-use.train.unknown");
        ride.player.saveData();
        payments.close(ride.trip, TripRecord.State.FAILED, reason);
        events.record(ride.player, TransitUse.EVENT_REFUSED, "train_failed");
    }

    /** @return 표를 만들 수 없으면 false. 이용 번호를 남겨 두고 다음 접속 때 다시 돌려준다 */
    private boolean returnTicket(Player player) {
        ItemStack ticket;
        try {
            ticket = CustomItems.create(config.get().train().ticket().item(), 1);
        } catch (IllegalStateException e) {
            plugin.getLogger().severe("[교통] 기차표 아이템이 없어 표를 돌려주지 못했습니다. 다음 접속 때 다시 합니다: " + player.getName());
            return false;
        }
        player.getPersistentDataContainer().remove(tripKey);
        CustomItems.give(player, ticket);
        return true;
    }

    /** 다시 탈 수 있을 때까지 남은 초. */
    private int cooldown(Player player) {
        var used = player.getPersistentDataContainer().get(arrivedKey, PersistentDataType.LONG);
        return used == null ? 0 : TransitUse.secondsLeft(used, config.get().train().cooldownSeconds());
    }

    /** 다시 탈 수 있게 되면 알린다. */
    public ReadyNotices.Cooldown readyNotice() {
        return new ReadyNotices.Cooldown(this::cooldown, player -> messages.tell(player, "transit-use.train.ready"));
    }

    private void refuse(Player player, String event, String message) {
        messages.send(player, message);
        events.record(player, TransitUse.EVENT_REFUSED, "train_" + event);
    }

    private String name(String endId) {
        return config.get().train().end(endId).map(TrainLine.End::name).orElse(endId);
    }

    // --- 취소와 접속 종료 ---

    /** 취소 화면에서 취소를 눌렀다. 표는 돌려주지 않는다. */
    public void cancel(Player player) {
        var ride = rides.get(player.getUniqueId());
        if (ride == null) {
            messages.send(player, "transit-use.train.not-waiting");
            return;
        }
        if (ride.moving) {
            messages.send(player, "transit-use.in-use");
            return;
        }
        rides.remove(player.getUniqueId());
        player.getPersistentDataContainer().remove(tripKey);
        returns.bringBack(player, ride.from.platform(), "transit-use.train.cancelled");
        player.saveData();
        payments.close(ride.trip, TripRecord.State.CANCELLED, "chosen");
        events.record(player, TransitUse.EVENT_CANCEL, "train_chosen");
    }

    @EventHandler
    public void onSneak(PlayerToggleSneakEvent event) {
        var ride = rides.get(event.getPlayer().getUniqueId());
        if (event.isSneaking() && ride != null && !ride.moving
                && !TransitScreens.openMenu(plugin, event.getPlayer(), config.get().train().cancelMenu())) {
            messages.send(event.getPlayer(), "transit-use.train.cancel-command");
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        var ride = rides.remove(event.getPlayer().getUniqueId());
        if (ride != null && !payments.stopping()) {
            payments.close(ride.trip, TripRecord.State.CANCELLED, "quit"); // 표는 돌려주지 않고, 다음 접속 때 승강장으로 보낸다
            events.record(event.getPlayer(), TransitUse.EVENT_CANCEL, "train_quit");
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        resume(event.getPlayer());
    }

    private void resume(Player player) {
        var saved = player.getPersistentDataContainer().get(tripKey, PersistentDataType.STRING);
        if (saved == null) {
            return;
        }
        var parts = saved.split(";", 2);
        UUID id;
        try {
            id = UUID.fromString(parts[0]);
        } catch (IllegalArgumentException e) {
            player.getPersistentDataContainer().remove(tripKey);
            return;
        }
        payments.outcome(player.getUniqueId(), id, found -> {
            if (!player.isOnline()) {
                return;
            }
            var place = parts.length == 2 ? parts[1] : "";
            if (found == null) {
                plugin.getLogger().severe("[교통] 기차 이용 기록을 읽지 못했습니다. 다음 접속 때 다시 확인합니다: " + id + " " + player.getName());
                returns.bringBack(player, place, "transit-use.train.unknown");
                return;
            }
            var state = found.map(TripRecord::state).orElse(TripRecord.State.FAILED); // 기록하기 전에 꺼졌으면 표만 없어진 것이다
            var arrival = found.flatMap(trip -> config.get().train().end(trip.toId())).map(end -> TransitReturns.format(end.arrive()));
            if (state == TripRecord.State.COMPLETED && arrival.isPresent()) {
                arrived(player, found.get().endedAt().orElse(System.currentTimeMillis()));
                returns.bringBack(player, arrival.get(), "transit-use.train.arrived-late");
            } else if (state == TripRecord.State.CANCELLED || state == TripRecord.State.COMPLETED) {
                player.getPersistentDataContainer().remove(tripKey);
                returns.bringBack(player, place, "transit-use.train.quit");
            } else {
                returns.bringBack(player, place, returnTicket(player) ? "transit-use.train.refunded" : "transit-use.train.unknown");
            }
            player.saveData();
        });
    }

    void shutdown() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        rides.clear(); // 표는 다음 접속 때 돌려준다
    }
}
