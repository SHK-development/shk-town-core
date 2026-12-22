package kr.shkworld.shktown.service.transit;

import kr.shkworld.shktown.core.transit.BlockedState;
import kr.shkworld.shktown.core.transit.BusRoute;
import kr.shkworld.shktown.core.transit.Refusal;
import kr.shkworld.shktown.core.transit.RideWait;
import kr.shkworld.shktown.core.transit.Station;
import kr.shkworld.shktown.core.transit.TaxiWait;
import kr.shkworld.shktown.core.transit.TrainMenu;
import kr.shkworld.shktown.core.transit.TransitConfig;
import kr.shkworld.shktown.core.transit.TransitMenu;
import kr.shkworld.shktown.core.transit.TransitMode;
import kr.shkworld.shktown.core.transit.TransitNetwork;
import kr.shkworld.shktown.core.transit.TransitOptions;
import kr.shkworld.shktown.core.transit.TripDecision;
import kr.shkworld.shktown.core.transit.TripPolicy;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.alpha.PlayEvents;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 플레이어의 교통 이용 흐름 (TRANSIT-REQ-053~066). 정류장·역·승강장에서 목적지를 고르면 {@link TripService}로 요금을 내고
 * 이동하고, 순환 버스는 노선을 고르면 {@link BusBoarding}이 요금을 확보하고 기다렸다가 태운다. 여기서는 위치에서 수단을 정하고, 목적지를 검증하고, 택시 재사용 대기와 중복 이용을 다룬다. 우클릭·화면·명령·값이 모두 이
 * 클래스를 쓴다.
 *
 * <p>모든 메서드는 메인 스레드에서 부른다. 택시는 바로 출발한다. 설정으로 출발 대기를 켜면 {@link #CHECK_TICKS}틱마다
 * {@link TaxiWait}로 판정하며, 움직임·피해·이용 불가 상태·접속 종료가 있으면 요금을 받기 전에 취소한다.
 */
public final class TransitUse implements Listener {
    /** 우클릭한 자리에서 이만큼(블록) 벗어나면 우클릭한 정류장을 잊는다. */
    private static final double FOCUS_RANGE = 3;
    /** 대기 중 판정 간격(틱). */
    static final int CHECK_TICKS = 5;
    /** 알파 데이터 이벤트 종류 (소문자·숫자·밑줄 24자 이하). */
    static final String EVENT_RIDE = "transit_ride";
    static final String EVENT_REFUSED = "transit_refused";
    static final String EVENT_CANCEL = "transit_cancel";

    private final JavaPlugin plugin;
    private final Messages messages;
    private final Supplier<TransitConfig> config;
    private final Function<Player, Set<BlockedState>> activeStates;
    private final TripFareService fares;
    private final String currency;
    private final PlayEvents events;
    /** 지금은 null일 수 있다: 결제 확인을 쓸 수 없으면 이용만 막고 목록·값은 그대로 보여 준다. */
    private final TripService trips;
    private final BusRides buses;
    /** 순환 버스 요금을 확보할 수 없으면 둘 다 null이다. */
    private final TripPayments payments;
    private final BusBoarding boarding;
    /** 이용 기록이나 결제를 쓸 수 없으면 둘 다 null이다. */
    private final TrainRides trains;
    private final TrainTickets tickets;
    /** 이용 중인 플레이어 (택시 대기 포함, 이동이 끝날 때까지). 메인 스레드에서만 접근한다. */
    private final Map<UUID, Waiting> using = new HashMap<>();
    /** 마지막으로 우클릭한 정류장·승강장. 그 자리에 있는 동안은 더 가까운 다른 지점보다 앞선다. */
    private final Map<UUID, Focus> focus = new HashMap<>();
    private final Map<UUID, Seen> seen = new HashMap<>();
    /** 택시를 마지막으로 이용한 시각(ms). 다시 접속해도 재사용 대기가 이어진다. */
    private final NamespacedKey taxiKey;

    private record Focus(Station station, Location at) {
    }

    /** 한 틱에 화면 값 수백 개를 읽으므로 그 틱 동안 같은 결과를 쓴다. */
    private record Seen(int tick, TransitMenu.View view) {
    }

    private static final class Waiting {
        BukkitTask task;
        boolean damaged;
    }

    /**
     * @param trips 결제 확인을 쓸 수 없으면 null
     * @param payments 순환 버스 요금을 확보할 수 없으면 null, 이때 {@code boarding}, {@code trains}, {@code tickets}도 null
     * @param fares 같은 이유로 null일 수 있다 (잔액을 읽지 못한 것으로 본다)
     */
    public TransitUse(JavaPlugin plugin, Messages messages, Supplier<TransitConfig> config,
                      Function<Player, Set<BlockedState>> activeStates, TripService trips,
                      BusRides buses, TripPayments payments, BusBoarding boarding, TrainRides trains, TrainTickets tickets,
                      TripFareService fares, String currency, PlayEvents events) {
        this.plugin = plugin;
        this.messages = messages;
        this.config = config;
        this.activeStates = activeStates;
        this.trips = trips;
        this.buses = buses;
        this.payments = payments;
        this.boarding = boarding;
        this.trains = trains;
        this.tickets = tickets;
        this.fares = fares;
        this.currency = currency;
        this.events = events;
        this.taxiKey = new NamespacedKey(plugin, "transit_taxi_used");
    }

    // --- 조회 (메뉴 값·목록) ---

    /** 지금 이용하는 정류장·역·승강장. 방금 우클릭한 곳, 없으면 반경 안에서 가장 가까운 곳. */
    public Optional<TransitOptions.Here> here(Player player) {
        var current = config.get();
        var at = player.getLocation();
        var focused = Optional.ofNullable(focus.get(player.getUniqueId()))
                .filter(clicked -> clicked.at().getWorld().equals(at.getWorld()) && clicked.at().distance(at) <= FOCUS_RANGE)
                .flatMap(clicked -> current.network().station(clicked.station().mode(), clicked.station().id()))
                .map(station -> new TransitOptions.Here(station,
                        at.distance(new Location(at.getWorld(), station.x(), station.y(), station.z()))));
        if (focused.isPresent()) {
            return focused;
        }
        focus.remove(player.getUniqueId());
        return TransitOptions.nearest(current, at.getWorld().getName(), at.getX(), at.getY(), at.getZ());
    }

    /** 이 정류장·승강장을 우클릭했다. */
    void focus(Player player, Station station) {
        focus.put(player.getUniqueId(), new Focus(station, player.getLocation()));
        seen.remove(player.getUniqueId());
    }

    /** 이용 화면에 보일 값. */
    public TransitMenu.View view(Player player) {
        var tick = plugin.getServer().getCurrentTick();
        var last = seen.get(player.getUniqueId());
        if (last == null || last.tick() != tick) {
            last = new Seen(tick, look(player));
            seen.put(player.getUniqueId(), last);
        }
        return last.view();
    }

    private TransitMenu.View look(Player player) {
        var current = config.get();
        var here = here(player);
        var options = here.map(h -> TransitOptions.destinations(current, h.station())).orElse(List.of());
        var balance = fares == null || here.isEmpty() ? Optional.<BigDecimal>empty()
                : fares.balance(player.getUniqueId(), currency);
        var arrivals = here.map(TransitOptions.Here::station).filter(station -> station.mode() == TransitMode.BUS)
                .map(station -> buses.arrivals(current, station, fare -> TripPolicy.fundsCheck(fare, balance).isEmpty())).orElse(List.of());
        return new TransitMenu.View(here, options, index -> {
            var fare = options.get(index).fare();
            return fare.isPresent() && TripPolicy.fundsCheck(fare.getAsLong(), balance).isEmpty();
        }, arrivals, taxiCooldown(player));
    }

    /** 택시를 다시 이용할 수 있을 때까지 남은 초. */
    private int taxiCooldown(Player player) {
        var used = player.getPersistentDataContainer().get(taxiKey, PersistentDataType.LONG);
        if (used == null) {
            return 0;
        }
        return secondsLeft(used, config.get().taxiRide().cooldownSeconds());
    }

    /** {@code used}(ms)부터 {@code cooldownSeconds}가 지나려면 남은 초. 서버 시계를 뒤로 돌려도 설정한 시간보다 오래 막지 않는다. */
    static int secondsLeft(long used, int cooldownSeconds) {
        long total = cooldownSeconds * 1000L;
        return (int) Math.max(0, Math.ceilDiv(Math.min(total, used + total - System.currentTimeMillis()), 1000L));
    }

    public TransitConfig config() {
        return config.get();
    }

    public BusRides buses() {
        return buses;
    }

    /** 표를 쓰고 기다리는 기차. */
    public Optional<TrainMenu.Waiting> train(Player player) {
        return trains == null ? Optional.empty() : trains.waiting(player);
    }

    /** 기차표 구매 화면의 값. */
    TrainMenu.Tickets tickets(Player player) {
        return tickets == null ? new TrainMenu.Tickets(config.get().train().ticket().price(), 1, 0, Optional.empty(), false)
                : tickets.view(player);
    }

    // --- 이용 ---

    public void buyTickets(Player player, String amount) {
        if (tickets == null) {
            messages.send(player, "transit.unavailable");
        } else {
            tickets.buy(player, amount);
        }
    }

    public void cancelTrain(Player player) {
        if (trains == null) {
            messages.send(player, "transit-use.train.not-waiting");
        } else {
            trains.cancel(player);
        }
    }

    boolean gate(Block block) {
        return config.get().train().gateAt(block.getWorld().getName(), block.getX(), block.getY(), block.getZ()).isPresent();
    }

    /** 개찰구나 기차를 우클릭했다. */
    void boardTrain(Player player, Block gate) {
        if (trains == null) {
            messages.send(player, "transit.unavailable");
        } else if (free(player)) {
            trains.board(player, gate);
        }
    }

    /** 지금 선 정류장에서 순환 노선을 골라 탑승을 신청한다. */
    public void board(Player player, String routeId) {
        if (!free(player)) {
            return;
        }
        if (payments == null || !payments.available()) {
            messages.show(player, messages.get("transit.unavailable"));
            return;
        }
        var current = config.get();
        var stop = here(player).map(TransitOptions.Here::station).filter(station -> station.mode() == TransitMode.BUS);
        if (stop.isEmpty()) {
            messages.send(player, "transit-use.not-here");
            return;
        }
        var route = current.network().route(TransitNetwork.key(routeId)).filter(BusRoute::scheduled);
        if (route.isEmpty() || !route.get().serves(stop.get().id())) {
            messages.send(player, "transit-use.bus.no-line");
            return;
        }
        var decision = new TripPolicy(current).decideBoarding(route.get(), stop.get().id(), activeStates.apply(player));
        if (decision instanceof TripDecision.Refused refused) {
            refuse(player, current, stop.get(), refused);
            return;
        }
        var accepted = (TripDecision.Accepted) decision;
        if (lacksFunds(player, accepted)) {
            refuse(player, TransitMode.BUS, new TripOutcome.Refused(Refusal.INSUFFICIENT_FUNDS, null, accepted.fare()));
            return;
        }
        boarding.request(player, route.get(), accepted);
    }

    /** 새로 이용할 수 있는가. 아니면 이유를 알린다. */
    private boolean ready(Player player) {
        if (!free(player)) {
            return false;
        }
        if (trips == null) {
            messages.send(player, "transit.unavailable");
        }
        return trips != null;
    }

    /** 다른 교통을 이용하고 있지 않은가. 이용 중이면 알린다. */
    private boolean free(Player player) {
        String refusal = buses.riding(player) ? "transit-use.bus.riding"
                : using.containsKey(player.getUniqueId()) || boarding != null && boarding.waiting(player)
                || trains != null && trains.riding(player) ? "transit-use.in-use" : null;
        if (refusal != null) {
            messages.send(player, refusal);
        }
        return refusal == null;
    }

    /** 지금 선 정류장에서 {@code destinationId}로 간다. 결과는 플레이어에게 직접 알린다. */
    public void use(Player player, String destinationId) {
        if (!ready(player)) {
            return;
        }
        var current = config.get();
        var here = here(player);
        if (here.isEmpty()) {
            messages.send(player, "transit-use.not-here");
            return;
        }
        var from = here.get().station();
        var decision = decide(player, current, from, destinationId);
        if (decision instanceof TripDecision.Refused refused) {
            if (refused.reason() == Refusal.NO_ROUTE && scheduledStop(current, from)) {
                messages.send(player, "transit-use.bus.board-by-click");
                return;
            }
            refuse(player, current, from, refused);
            return;
        }
        var accepted = (TripDecision.Accepted) decision;
        if (lacksFunds(player, accepted)) {
            refuse(player, from.mode(), new TripOutcome.Refused(Refusal.INSUFFICIENT_FUNDS, null, accepted.fare()));
            return;
        }
        var cooldown = from.mode() == TransitMode.TAXI ? taxiCooldown(player) : 0;
        if (cooldown > 0) {
            messages.send(player, "transit-use.taxi-cooldown", "time", TransitMenu.duration(cooldown));
            events.record(player, EVENT_REFUSED, "taxi_cooldown");
            return;
        }
        start(player, current, accepted);
    }

    /** 요금 확인 화면이 플레이어에게 보여 준 내용. */
    public record Quote(String fromId, String toId, long fare) {
    }

    /** 확인한 요금으로 이용을 요청한 결과. */
    public enum Confirmed {
        STARTED,
        /** 화면을 연 승강장을 벗어났다. */
        AWAY,
        /** 이제 갈 수 없는 목적지다. */
        GONE,
        FARE_CHANGED,
        NO_FUNDS,
        COOLDOWN,
        /** 그 밖의 이유로 거절했고 이유를 이미 알렸다. */
        REFUSED
    }

    /**
     * 화면에서 요금을 확인한 택시를 이용한다. 출발지나 요금이 확인한 것과 다르면 결제하지 않는다. {@link TripService#ride}가 같은
     * 틱에 요금을 정하므로 여기서 같으면 실제로 내는 금액도 같다. {@link Confirmed#REFUSED} 말고는 호출한 화면이 결과를 알린다.
     */
    public Confirmed confirm(Player player, Quote quote) {
        if (!ready(player)) {
            return Confirmed.REFUSED;
        }
        var current = config.get();
        var from = here(player).map(TransitOptions.Here::station)
                .filter(station -> station.mode() == TransitMode.TAXI && station.id().equals(quote.fromId()));
        if (from.isEmpty()) {
            return Confirmed.AWAY;
        }
        var decision = decide(player, current, from.get(), quote.toId());
        if (decision instanceof TripDecision.Refused refused) {
            return switch (refused.reason()) {
                case UNKNOWN_STATION, SAME_STATION, NO_ROUTE, OTHER_ISLAND -> Confirmed.GONE;
                default -> {
                    refuse(player, current, from.get(), refused);
                    yield Confirmed.REFUSED;
                }
            };
        }
        var accepted = (TripDecision.Accepted) decision;
        if (accepted.fare() != quote.fare()) {
            return Confirmed.FARE_CHANGED;
        }
        if (lacksFunds(player, accepted)) {
            events.record(player, EVENT_REFUSED, "taxi_" + TripMessages.key(Refusal.INSUFFICIENT_FUNDS));
            return Confirmed.NO_FUNDS;
        }
        if (taxiCooldown(player) > 0) {
            events.record(player, EVENT_REFUSED, "taxi_cooldown");
            return Confirmed.COOLDOWN;
        }
        start(player, current, accepted);
        return Confirmed.STARTED;
    }

    private TripDecision decide(Player player, TransitConfig current, Station from, String destinationId) {
        return new TripPolicy(current).decide(from.mode(), from.id(), destinationId, activeStates.apply(player));
    }

    private boolean lacksFunds(Player player, TripDecision.Accepted accepted) {
        return TripPolicy.fundsCheck(accepted.fare(), fares == null ? Optional.empty()
                : fares.balance(player.getUniqueId(), currency)).isPresent();
    }

    private void start(Player player, TransitConfig current, TripDecision.Accepted accepted) {
        if (accepted.from().mode() == TransitMode.TAXI && current.taxiRide().waitSeconds() > 0) {
            wait(player, current, accepted);
        } else {
            ride(player, accepted.from(), accepted.to());
        }
    }

    /** 순환 버스가 서는 정류장인가. 이런 곳에서는 목적지를 고르지 않고 버스를 우클릭해 탄다. */
    static boolean scheduledStop(TransitConfig current, Station station) {
        return station.mode() == TransitMode.BUS
                && current.network().routesServing(station.id()).stream().anyMatch(BusRoute::scheduled);
    }

    private void refuse(Player player, TransitConfig current, Station from, TripDecision.Refused refused) {
        refuse(player, from.mode(), new TripOutcome.Refused(refused.reason(), refused.state(), current.fare(from.mode()).orElse(0L)));
    }

    private void refuse(Player player, TransitMode mode, TripOutcome.Refused refused) {
        messages.show(player, TripMessages.of(messages, refused));
        events.record(player, EVENT_REFUSED, mode.key() + "_" + TripMessages.key(refused.reason()));
    }

    private void ride(Player player, Station from, Station to) {
        var id = player.getUniqueId();
        using.put(id, new Waiting());
        trips.ride(player, from.mode(), from.id(), to.id(), outcome -> {
            using.remove(id);
            var moved = outcome instanceof TripOutcome.Arrived || outcome instanceof TripOutcome.RecordFailed failed && failed.moved();
            if (moved && from.mode() == TransitMode.TAXI) {
                player.getPersistentDataContainer().set(taxiKey, PersistentDataType.LONG, System.currentTimeMillis());
            }
            if (!player.isOnline()) {
                return;
            }
            messages.show(player, TripMessages.of(messages, outcome));
            if (outcome instanceof TripOutcome.Arrived) {
                events.record(player, EVENT_RIDE, from.mode().key());
            } else {
                events.record(player, EVENT_REFUSED, from.mode().key() + "_" + kind(outcome));
            }
        });
    }

    /** 이동하지 못한 결과의 알파 데이터 이름. */
    static String kind(TripOutcome outcome) {
        return outcome.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT);
    }

    // --- 택시 대기 ---

    private void wait(Player player, TransitConfig current, TripDecision.Accepted accepted) {
        var id = player.getUniqueId();
        var settings = current.taxiRide();
        var wait = new TaxiWait(taxiSpot(player), settings.waitSeconds() * 20, settings.moveTolerance(), settings.cancelOnDamage());
        var state = new Waiting();
        using.put(id, state);
        messages.send(player, "transit-use.taxi-wait", "station", accepted.to().name(), "seconds",
                String.valueOf(settings.waitSeconds()), "fare", String.format("%,d", accepted.fare()));
        int[] elapsed = {0};
        state.task = plugin.getServer().getScheduler().runTaskTimer(plugin, () -> {
            elapsed[0] += CHECK_TICKS;
            var blocked = activeStates.apply(player).stream().anyMatch(config.get().blocked()::contains);
            var result = wait.check(elapsed[0], taxiSpot(player), state.damaged, player.isOnline(), blocked);
            if (result == TaxiWait.Result.WAITING) {
                if (elapsed[0] % 20 == 0) {
                    player.sendActionBar(messages.get("transit-use.taxi-countdown", "seconds",
                            String.valueOf(wait.remainingSeconds(elapsed[0]))));
                }
                return;
            }
            state.task.cancel();
            if (result.cancelled()) {
                using.remove(id);
                if (result != TaxiWait.Result.OFFLINE) {
                    messages.send(player, "transit-use.taxi-cancel." + result.key());
                }
                events.record(player, EVENT_CANCEL, "taxi_" + result.key());
                return;
            }
            using.remove(id); // 이동 요청이 다시 표시한다
            ride(player, accepted.from(), accepted.to());
        }, CHECK_TICKS, CHECK_TICKS);
    }

    private static TaxiWait.Spot taxiSpot(Player player) {
        var location = player.getLocation();
        return new TaxiWait.Spot(location.getWorld().getName(), location.getX(), location.getY(), location.getZ());
    }

    static RideWait.Spot spot(Player player) {
        var location = player.getLocation();
        return new RideWait.Spot(location.getWorld().getName(), location.getX(), location.getY(), location.getZ());
    }

    /** 가상 체력(HealthService)이 HIGHEST에서 바닐라 피해를 0으로 바꾸므로 그 전(HIGH)에 본다 (QA 2026-12-20). */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player && event.getFinalDamage() > 0) {
            var waiting = using.get(player.getUniqueId());
            if (waiting != null) {
                waiting.damaged = true;
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        focus.remove(event.getPlayer().getUniqueId());
        seen.remove(event.getPlayer().getUniqueId());
    }

    /** 플러그인이 꺼질 때 대기 작업을 거둔다 (Bukkit도 거두지만 상태를 비워 둔다). */
    public void shutdown() {
        using.values().forEach(waiting -> {
            if (waiting.task != null) {
                waiting.task.cancel();
            }
        });
        using.clear();
        if (boarding != null) {
            boarding.shutdown();
        }
        if (trains != null) {
            trains.shutdown();
        }
        buses.shutdown();
    }
}
