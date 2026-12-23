package kr.shkworld.shktown.service.transit;

import kr.shkworld.shktown.core.transit.BlockedState;
import kr.shkworld.shktown.core.transit.BusRoute;
import kr.shkworld.shktown.core.transit.BusWait;
import kr.shkworld.shktown.core.transit.Refusal;
import kr.shkworld.shktown.core.transit.RideWait;
import kr.shkworld.shktown.core.transit.Station;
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
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 플레이어의 버스·기차 이용 흐름 (TRANSIT-REQ-053~066). 바로 이동하는 버스는 목적지를 고르면 {@link TripService}로 요금을 내고
 * 이동하고, 순환 버스는 노선을 고르면 {@link BusBoarding}이 요금을 확보하고 기다렸다가 태운다. 택시는 {@link TaxiDesk}가 받는다.
 * 여기서는 지금 있는 정류장을 정하고, 목적지를 검증하고, 중복 이용을 막는다. 우클릭·화면·명령·값이 모두 이 클래스를 쓴다.
 *
 * <p>모든 메서드는 메인 스레드에서 부른다.
 */
public final class TransitUse implements Listener {
    /** 우클릭한 자리에서 이만큼(블록) 벗어나면 우클릭한 정류장을 잊는다. */
    private static final double FOCUS_RANGE = 3;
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
    /** 이용 기록이나 결제를 쓸 수 없으면 셋 다 null이다. */
    private final TrainRides trains;
    private final TrainTickets tickets;
    private final TaxiRides taxis;
    /** 바로 이동하는 버스를 이용 중인 플레이어 (이동이 끝날 때까지). 메인 스레드에서만 접근한다. */
    private final Set<UUID> using = new HashSet<>();
    /** 마지막으로 우클릭한 정류장. 그 자리에 있는 동안은 더 가까운 다른 지점보다 앞선다. */
    private final Map<UUID, Focus> focus = new HashMap<>();
    private final Map<UUID, Seen> seen = new HashMap<>();

    private record Focus(Station station, Location at) {
    }

    /** 한 틱에 화면 값 수백 개를 읽으므로 그 틱 동안 같은 결과를 쓴다. */
    private record Seen(int tick, TransitMenu.View view) {
    }

    /**
     * @param trips 결제 확인을 쓸 수 없으면 null
     * @param payments 순환 버스 요금을 확보할 수 없으면 null, 이때 {@code boarding}, {@code trains}, {@code tickets}, {@code taxis}도 null
     * @param fares 같은 이유로 null일 수 있다 (잔액을 읽지 못한 것으로 본다)
     */
    public TransitUse(JavaPlugin plugin, Messages messages, Supplier<TransitConfig> config,
                      Function<Player, Set<BlockedState>> activeStates, TripService trips,
                      BusRides buses, TripPayments payments, BusBoarding boarding, TrainRides trains, TrainTickets tickets,
                      TaxiRides taxis, TripFareService fares, String currency, PlayEvents events) {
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
        this.taxis = taxis;
        this.fares = fares;
        this.currency = currency;
        this.events = events;
    }

    // --- 조회 (메뉴 값·목록) ---

    /** 지금 이용하는 정류장. 방금 우클릭한 곳, 없으면 반경 안에서 가장 가까운 곳. */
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

    /** 이 정류장을 우클릭했다. */
    void focus(Player player, Station station) {
        focus.put(player.getUniqueId(), new Focus(station, player.getLocation()));
        seen.remove(player.getUniqueId());
    }

    /** 승차장 표지판을 우클릭했다. 택시는 휴대폰에서 부른다. */
    void pointToPhone(Player player) {
        messages.send(player, "transit-use.taxi.use-phone");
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
        }, arrivals);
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

    /** 예약하고 기다리는 버스. */
    public Optional<BusWait> busWait(Player player) {
        return boarding == null ? Optional.empty() : boarding.view(player);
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

    public void cancelBus(Player player) {
        if (boarding == null) {
            messages.send(player, "transit-use.bus.not-waiting");
        } else {
            boarding.cancel(player);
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

    /** 이 블록을 노선도로 쓰는 버스 정류장. */
    Optional<Station> stopByMap(Block block) {
        return config.get().network().stopByMap(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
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
                : taxis != null && taxis.riding(player) || busy(player) ? "transit-use.in-use" : null;
        if (refusal != null) {
            messages.send(player, refusal);
        }
        return refusal == null;
    }

    /** 버스·택시 안이거나 기차를 기다리는가. 신청하고 밖에서 기다리는 동안은 아니다. */
    public boolean aboard(Player player) {
        return buses.riding(player) || taxis != null && taxis.boarded(player) || train(player).isPresent();
    }

    /** 버스, 기차, 택시를 부르거나 타는 중인가. */
    public boolean using(Player player) {
        return busy(player) || taxis != null && taxis.riding(player);
    }

    /** 택시가 아닌 교통을 이용하는 중인가. */
    boolean busy(Player player) {
        return buses.riding(player) || using.contains(player.getUniqueId()) || boarding != null && boarding.waiting(player)
                || trains != null && trains.riding(player);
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
        ride(player, from, accepted.to());
    }

    private TripDecision decide(Player player, TransitConfig current, Station from, String destinationId) {
        return new TripPolicy(current).decide(from.mode(), from.id(), destinationId, activeStates.apply(player));
    }

    private boolean lacksFunds(Player player, TripDecision.Accepted accepted) {
        return TripPolicy.fundsCheck(accepted.fare(), fares == null ? Optional.empty()
                : fares.balance(player.getUniqueId(), currency)).isPresent();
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
        using.add(id);
        trips.ride(player, from.mode(), from.id(), to.id(), outcome -> {
            using.remove(id);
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

    static RideWait.Spot spot(Player player) {
        var location = player.getLocation();
        return new RideWait.Spot(location.getWorld().getName(), location.getX(), location.getY(), location.getZ());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        focus.remove(event.getPlayer().getUniqueId());
        seen.remove(event.getPlayer().getUniqueId());
    }

    /** 플러그인이 꺼질 때 대기 작업을 거둔다 (Bukkit도 거두지만 상태를 비워 둔다). */
    public void shutdown() {
        using.clear();
        if (boarding != null) {
            boarding.shutdown();
        }
        if (trains != null) {
            trains.shutdown();
        }
        if (taxis != null) {
            taxis.shutdown();
        }
        buses.shutdown();
    }
}
