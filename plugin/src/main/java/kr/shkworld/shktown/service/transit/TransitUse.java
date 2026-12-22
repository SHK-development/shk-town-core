package kr.shkworld.shktown.service.transit;

import kr.shkworld.shktown.core.transit.BlockedState;
import kr.shkworld.shktown.core.transit.Refusal;
import kr.shkworld.shktown.core.transit.Station;
import kr.shkworld.shktown.core.transit.TaxiWait;
import kr.shkworld.shktown.core.transit.TransitConfig;
import kr.shkworld.shktown.core.transit.TransitMenu;
import kr.shkworld.shktown.core.transit.TransitMode;
import kr.shkworld.shktown.core.transit.TransitOptions;
import kr.shkworld.shktown.core.transit.TripDecision;
import kr.shkworld.shktown.core.transit.TripPolicy;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.alpha.PlayEvents;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 플레이어의 교통 이용 흐름 (TRANSIT-DEC-001·002·004·005 PM 임시 결정 2026-12-18). 정류장·역·승강장 반경 안에서 목적지를 고르면
 * 기차는 바로, 택시는 짧은 대기 뒤에 {@link TripService#ride}로 이동하고, 버스는 {@link BusRides}가 정류장에 서는 버스에 태운다. 요금 결제·환불·이동은 모두 TripService가 하며
 * 여기서는 위치에서 수단을 정하고, 목적지를 검증하고, 택시 대기와 중복 이용을 다룬다. 메뉴(NPC)·명령·값이 모두 이 클래스를 쓴다.
 *
 * <p>모든 메서드는 메인 스레드에서 부른다. 택시 대기는 {@link #CHECK_TICKS}틱마다 {@link TaxiWait}로 판정하며, 움직임·피해·
 * 이용 불가 상태·접속 종료가 있으면 요금을 받기 전에 취소한다. 대기 중이거나 이동이 끝나지 않은 플레이어의 새 요청은 받지 않는다.
 */
public final class TransitUse implements Listener {
    /** 대기 중 판정 간격(틱). */
    static final int CHECK_TICKS = 5;
    /** 알파 데이터 이벤트 종류 (소문자·숫자·밑줄 24자 이하). */
    static final String EVENT_RIDE = "transit_ride";
    static final String EVENT_REFUSED = "transit_refused";
    static final String EVENT_CANCEL = "transit_cancel";

    private final JavaPlugin plugin;
    private final Messages messages;
    private final Supplier<TransitConfig> config;
    /** 택시 목적지 중 내비 분류에서 가져오는 것 (TripService와 같은 함수). */
    private final Function<Set<String>, List<Station>> taxiExtras;
    private final Function<Player, Set<BlockedState>> activeStates;
    private final TripFareService fares;
    private final String currency;
    private final PlayEvents events;
    /** 지금은 null일 수 있다: 결제 확인을 쓸 수 없으면 이용만 막고 목록·값은 그대로 보여 준다. */
    private final TripService trips;
    private final BusRides buses;
    /** 이용 중인 플레이어 (택시 대기 포함, 이동이 끝날 때까지). 메인 스레드에서만 접근한다. */
    private final Map<UUID, Waiting> using = new HashMap<>();

    private static final class Waiting {
        BukkitTask task;
        boolean damaged;
    }

    /**
     * @param trips 결제 확인을 쓸 수 없으면 null
     * @param fares 같은 이유로 null일 수 있다 (잔액을 읽지 못한 것으로 본다)
     */
    public TransitUse(JavaPlugin plugin, Messages messages, Supplier<TransitConfig> config,
                      Function<Set<String>, List<Station>> taxiExtras, Function<Player, Set<BlockedState>> activeStates,
                      TripService trips, BusRides buses, TripFareService fares, String currency, PlayEvents events) {
        this.plugin = plugin;
        this.messages = messages;
        this.config = config;
        this.taxiExtras = taxiExtras;
        this.activeStates = activeStates;
        this.trips = trips;
        this.buses = buses;
        this.fares = fares;
        this.currency = currency;
        this.events = events;
    }

    // --- 조회 (메뉴 값·목록) ---

    /** 지금 서 있는 정류장·역·승강장 (반경 안에서 가장 가까운 곳). */
    public Optional<TransitOptions.Here> here(Player player) {
        var location = player.getLocation();
        return TransitOptions.nearest(config.get(), location.getWorld().getName(), location.getX(), location.getY(),
                location.getZ());
    }

    /** 여기서 갈 수 있는 목적지. 정류장 근처가 아니면 빈 목록. */
    public List<TransitOptions.Option> options(Player player) {
        return options(config.get(), here(player));
    }

    public List<TransitOptions.Option> options(TransitConfig current, Optional<TransitOptions.Here> here) {
        return here.map(h -> TransitOptions.destinations(current, h.station(), taxiExtras)).orElse(List.of());
    }

    /** 잔액이 이 목적지의 요금 이상인가. 요금이 없거나 잔액을 읽지 못하면 아니다. */
    public boolean enough(Player player, TransitOptions.Option option) {
        if (fares == null || option.fare().isEmpty()) {
            return false;
        }
        return fares.balance(player.getUniqueId(), currency)
                .map(balance -> balance.compareTo(java.math.BigDecimal.valueOf(option.fare().getAsLong())) >= 0).orElse(false);
    }

    public TransitConfig config() {
        return config.get();
    }

    public BusRides buses() {
        return buses;
    }

    /** 버스 정류장에 있을 때, 이 목적지로 가는 노선과 버스가 올 때까지 남은 초. */
    public Optional<TransitMenu.BusCall> nextBus(TransitConfig current, Optional<TransitOptions.Here> here,
                                                 TransitOptions.Option option) {
        return here.filter(h -> h.station().mode() == TransitMode.BUS)
                .flatMap(h -> buses.nextBus(current, h.station().id(), option.station().id()));
    }

    // --- 이용 ---

    /** 지금 선 정류장에서 {@code destinationId}로 간다. 버스를 타고 있으면 내릴 정류장을 바꾼다. 결과는 플레이어에게 직접 알린다. */
    public void use(Player player, String destinationId) {
        var id = player.getUniqueId();
        if (buses.riding(player)) {
            buses.redirect(player, destinationId);
            return;
        }
        if (using.containsKey(id) || buses.boarding(player)) {
            messages.send(player, "transit-use.in-use");
            return;
        }
        if (trips == null) {
            messages.send(player, "transit.unavailable");
            return;
        }
        var current = config.get();
        var here = here(player);
        if (here.isEmpty()) {
            messages.send(player, "transit-use.not-here");
            return;
        }
        var from = here.get().station();
        var decision = new TripPolicy(current, taxiExtras).decide(from.mode(), from.id(), destinationId,
                activeStates.apply(player));
        if (decision instanceof TripDecision.Refused refused) {
            refuse(player, from.mode(), new TripOutcome.Refused(refused.reason(), refused.state(),
                    current.fare(from.mode()).orElse(0L)));
            return;
        }
        var accepted = (TripDecision.Accepted) decision;
        var lack = TripPolicy.fundsCheck(accepted.fare(), fares == null ? Optional.empty() : fares.balance(id, currency));
        if (lack.isPresent()) {
            refuse(player, from.mode(), new TripOutcome.Refused(Refusal.INSUFFICIENT_FUNDS, null, accepted.fare()));
            return;
        }
        if (from.mode() == TransitMode.TAXI && current.taxiRide().waitSeconds() > 0) {
            wait(player, current, accepted);
        } else if (from.mode() == TransitMode.BUS) {
            buses.queue(player, from, accepted.to(), accepted.fare());
        } else {
            ride(player, from, accepted.to());
        }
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
        var wait = new TaxiWait(spot(player), settings.waitSeconds() * 20, settings.moveTolerance(), settings.cancelOnDamage());
        var state = new Waiting();
        using.put(id, state);
        messages.send(player, "transit-use.taxi-wait", "station", accepted.to().name(), "seconds",
                String.valueOf(settings.waitSeconds()), "fare", String.format("%,d", accepted.fare()));
        int[] elapsed = {0};
        state.task = plugin.getServer().getScheduler().runTaskTimer(plugin, () -> {
            elapsed[0] += CHECK_TICKS;
            var blocked = activeStates.apply(player).stream().anyMatch(config.get().blocked()::contains);
            var result = wait.check(elapsed[0], spot(player), state.damaged, player.isOnline(), blocked);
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

    private static TaxiWait.Spot spot(Player player) {
        var location = player.getLocation();
        return new TaxiWait.Spot(location.getWorld().getName(), location.getX(), location.getY(), location.getZ());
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

    /** 플러그인이 꺼질 때 대기 작업을 거둔다 (Bukkit도 거두지만 상태를 비워 둔다). */
    public void shutdown() {
        using.values().forEach(waiting -> {
            if (waiting.task != null) {
                waiting.task.cancel();
            }
        });
        using.clear();
        buses.shutdown();
    }
}
