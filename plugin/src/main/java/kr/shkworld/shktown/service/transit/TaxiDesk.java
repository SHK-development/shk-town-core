package kr.shkworld.shktown.service.transit;

import java.math.BigDecimal;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import kr.shkworld.shktown.core.transit.BlockedState;
import kr.shkworld.shktown.core.transit.Refusal;
import kr.shkworld.shktown.core.transit.Station;
import kr.shkworld.shktown.core.transit.TaxiKind;
import kr.shkworld.shktown.core.transit.TaxiMenu;
import kr.shkworld.shktown.core.transit.TaxiMenu.State;
import kr.shkworld.shktown.core.transit.TaxiRules;
import kr.shkworld.shktown.core.transit.TransitConfig;
import kr.shkworld.shktown.core.transit.TransitMenu;
import kr.shkworld.shktown.core.transit.TripDecision;
import kr.shkworld.shktown.core.transit.TripPolicy;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.alpha.PlayEvents;
import net.momirealms.craftengine.bukkit.api.CraftEngineBlocks;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 휴대폰 택시 앱: 종류를 고르고 목적지와 요금을 확인해 부르기까지 (TRANSIT-REQ-087~091). 부른 뒤는 {@link TaxiRides}가 맡는다.
 * 종류를 고르면 그 종류의 목적지 화면이 열리고, 결제할 때 자리·자격·잔액·목적지·빈 칸을 다시 확인한다.
 */
public final class TaxiDesk implements Listener {
    private final JavaPlugin plugin;
    private final Messages messages;
    private final TransitUse use;
    /** 요금을 확보할 수 없으면 null이다. */
    private final TaxiRides rides;
    private final Function<Player, Set<BlockedState>> activeStates;
    private final Predicate<Player> premium;
    private final TripFareService fares;
    private final String currency;
    private final PlayEvents events;
    /** 목적지를 고르고 있는 종류. */
    private final Map<UUID, TaxiKind> choosing = new HashMap<>();
    private final Map<UUID, Seen> seen = new HashMap<>();

    /** 한 틱에 화면 값 수백 개를 읽으므로 그 틱 동안 같은 결과를 쓴다. */
    private record Seen(int tick, Look look) {
    }

    /** 화면 값과 고르고 있는 종류의 출발지. */
    private record Look(TaxiMenu.View view, Optional<Station> from) {
    }

    /** 화면을 그리는 데 쓰는 값. 약도와 목록이 같은 값을 쓴다. */
    record Choice(TaxiKind kind, Station from, TaxiMenu.View view) {
    }

    /** 요금 확인 화면이 플레이어에게 보여 준 내용. */
    record Quote(TaxiKind kind, String fromId, String toId, long fare) {
    }

    /** 확인한 요금으로 택시를 부른 결과. */
    enum Confirmed {
        CALLED,
        /** 부를 수 있는 자리를 벗어났다. */
        AWAY,
        /** 이제 갈 수 없는 목적지다. */
        GONE,
        FARE_CHANGED,
        NO_FUNDS,
        COOLDOWN,
        /** 남은 택시가 없다. */
        FULL,
        /** 그 밖의 이유로 거절했고 이유를 이미 알렸다. */
        REFUSED
    }

    /**
     * @param rides 요금을 확보할 수 없으면 null
     * @param fares 같은 이유로 null일 수 있다 (잔액을 읽지 못한 것으로 본다)
     */
    public TaxiDesk(JavaPlugin plugin, Messages messages, TransitUse use, TaxiRides rides,
                    Function<Player, Set<BlockedState>> activeStates, Predicate<Player> premium, TripFareService fares,
                    String currency, PlayEvents events) {
        this.plugin = plugin;
        this.messages = messages;
        this.use = use;
        this.rides = rides;
        this.activeStates = activeStates;
        this.premium = premium;
        this.fares = fares;
        this.currency = currency;
        this.events = events;
    }

    // --- 화면 값 ---

    public TaxiMenu.View view(Player player) {
        return look(player).view();
    }

    /** 고르고 있는 종류와 지금 자리. 고르고 있지 않거나 부를 수 있는 자리가 아니면 비어 있다. */
    Optional<Choice> choice(Player player) {
        var look = look(player);
        return look.view().choosing().flatMap(kind -> look.from().map(from -> new Choice(kind, from, look.view())));
    }

    public boolean choosing(Player player) {
        return choosing.containsKey(player.getUniqueId());
    }

    /** 목적지 고르기를 그만둔다 (다른 교통 화면을 열었다). */
    void forget(Player player) {
        choosing.remove(player.getUniqueId());
        seen.remove(player.getUniqueId());
    }

    private Look look(Player player) {
        var tick = plugin.getServer().getCurrentTick();
        var last = seen.get(player.getUniqueId());
        if (last == null || last.tick() != tick) {
            last = new Seen(tick, read(player));
            seen.put(player.getUniqueId(), last);
        }
        return last.look();
    }

    private Look read(Player player) {
        var current = use.config();
        var rules = current.taxi();
        var kind = Optional.ofNullable(choosing.get(player.getUniqueId()));
        var status = new EnumMap<TaxiKind, TaxiMenu.Status>(TaxiKind.class);
        for (var each : TaxiKind.values()) {
            status.put(each, status(player, current, each));
        }
        var from = kind.flatMap(value -> from(player, current, value));
        var options = from.map(station -> rules.destinations(current.network(), kind.orElseThrow(), station)).orElse(List.of());
        var balance = options.isEmpty() ? Optional.<BigDecimal>empty() : balance(player);
        return new Look(new TaxiMenu.View(kind, options,
                index -> TripPolicy.fundsCheck(options.get(index).fare().orElseThrow(), balance).isEmpty(), status,
                rides == null ? Optional.empty() : rides.call(player), rules.waitSeconds()), from);
    }

    private TaxiMenu.Status status(Player player, TransitConfig current, TaxiKind kind) {
        if (rides == null || !current.taxi().open(kind)) {
            return new TaxiMenu.Status(State.OFF, 0, 0, 0);
        }
        int free = rides.free(kind);
        int cooldown = rides.cooldown(player, kind);
        return new TaxiMenu.Status(state(player, current, kind, free, cooldown), free, current.taxi().plan(kind).cells().size(), cooldown);
    }

    private State state(Player player, TransitConfig current, TaxiKind kind, int free, int cooldown) {
        var call = rides.call(player);
        if (call.isPresent()) {
            return call.get().kind() != kind ? State.BLOCKED : call.get().riding() ? State.RIDING : State.RESERVED;
        }
        if (!rides.available()) {
            return State.OFF;
        }
        if (use.busy(player) || new TripPolicy(current).blocked(activeStates.apply(player)).isPresent()) {
            return State.BLOCKED;
        }
        if (kind == TaxiKind.VIP && !premium.test(player)) {
            return State.PREMIUM;
        }
        if (cooldown > 0) {
            return State.COOLDOWN;
        }
        if (free == 0) {
            return State.FULL;
        }
        return from(player, current, kind).isPresent() ? State.READY : State.AWAY;
    }

    private Optional<BigDecimal> balance(Player player) {
        return fares == null ? Optional.empty() : fares.balance(player.getUniqueId(), currency);
    }

    // --- 출발지 ---

    /** 지금 자리에서 이 종류를 부를 때의 출발지. 부를 수 있는 자리가 아니면 비어 있다. */
    private static Optional<Station> from(Player player, TransitConfig current, TaxiKind kind) {
        var at = player.getLocation();
        var world = at.getWorld().getName();
        var rules = current.taxi();
        if (kind == TaxiKind.NORMAL) {
            return rules.stand(current.network(), world, at.getX(), at.getY(), at.getZ());
        }
        return nearRoad(at, rules.road()) ? Optional.of(rules.spot(current.network(), world, at.getX(), at.getY(), at.getZ(),
                at.getYaw(), at.getPitch())) : Optional.empty();
    }

    private static boolean nearRoad(Location at, TaxiRules.Road road) {
        if (road.blocks().isEmpty()) {
            return false;
        }
        int reach = (int) Math.ceil(road.range());
        var feet = at.getBlock();
        for (int dx = -reach; dx <= reach; dx++) {
            for (int dz = -reach; dz <= reach; dz++) {
                if (!road.reaches(at.getX(), at.getZ(), feet.getX() + dx, feet.getZ() + dz)
                        || !at.getWorld().isChunkLoaded(feet.getX() + dx >> 4, feet.getZ() + dz >> 4)) {
                    continue;
                }
                for (int dy = -1 - road.height(); dy < road.height(); dy++) { // 발밑 블록을 가운데로 위아래
                    if (road.blocks().contains(id(feet.getRelative(dx, dy, dz)))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static String id(Block block) {
        var custom = CraftEngineBlocks.getCustomBlockState(block);
        return custom == null ? block.getType().getKey().toString() : custom.owner().value().id().toString();
    }

    // --- 고르기와 부르기 ---

    /** 휴대폰에서 종류를 골랐다. @return 목적지 화면을 열어도 되면 true. 아니면 이유를 알렸다 */
    public boolean choose(Player player, TaxiKind kind) {
        seen.remove(player.getUniqueId());
        var status = view(player).status(kind);
        if (status.state() != State.READY) {
            forget(player);
            refuse(player, kind, status);
            return false;
        }
        choosing.put(player.getUniqueId(), kind);
        seen.remove(player.getUniqueId());
        return true;
    }

    private void refuse(Player player, TaxiKind kind, TaxiMenu.Status status) {
        var state = status.state();
        var blocked = new TripPolicy(use.config()).blocked(activeStates.apply(player));
        if (state == State.BLOCKED && blocked.isPresent()) {
            messages.show(player, TripMessages.of(messages, new TripOutcome.Refused(blocked.get().reason(), blocked.get().state(), 0)));
        } else {
            var reason = switch (state) {
                case OFF -> "closed"; // off는 YAML에서 참·거짓으로 읽힌다
                case AWAY -> "away-" + kind.key();
                default -> state.key();
            };
            messages.show(player, messages.get("transit-use.taxi.state." + reason,
                    "time", TransitMenu.duration(status.cooldown())));
        }
        events.record(player, TransitUse.EVENT_REFUSED, "taxi_" + state.key());
    }

    /** 글 목록이나 목록 화면에서 목적지를 골랐다. 결과는 플레이어에게 직접 알린다. */
    public void call(Player player, String destinationId) {
        var choice = choice(player);
        if (choice.isEmpty()) {
            forget(player);
            messages.send(player, "taxi-map.away");
            return;
        }
        var kind = choice.get().kind();
        var decision = decide(player, kind, choice.get().from(), destinationId);
        if (decision instanceof TripDecision.Refused refused) {
            messages.show(player, TripMessages.of(messages, new TripOutcome.Refused(refused.reason(), refused.state(), 0)));
            return;
        }
        var accepted = (TripDecision.Accepted) decision;
        var result = confirm(player, new Quote(kind, accepted.from().id(), accepted.to().id(), accepted.fare()));
        switch (result) {
            case NO_FUNDS -> messages.show(player, TripMessages.of(messages,
                    new TripOutcome.Refused(Refusal.INSUFFICIENT_FUNDS, null, accepted.fare())));
            case FULL, COOLDOWN -> {
                seen.remove(player.getUniqueId());
                messages.show(player, messages.get("transit-use.taxi.state." + (result == Confirmed.FULL ? "full" : "cooldown"),
                        "time", TransitMenu.duration(rides.cooldown(player, kind))));
            }
            default -> {
                // 불렀거나 이유를 이미 알렸다
            }
        }
    }

    /**
     * 화면에서 요금을 확인한 택시를 부른다. 출발지나 요금이 확인한 것과 다르면 결제하지 않는다. {@link Confirmed#REFUSED} 말고는
     * 호출한 화면이 결과를 알린다.
     */
    Confirmed confirm(Player player, Quote quote) {
        seen.remove(player.getUniqueId());
        var kind = quote.kind();
        var status = view(player).status(kind);
        switch (status.state()) {
            case READY -> {
            }
            case AWAY -> {
                return Confirmed.AWAY;
            }
            case COOLDOWN -> {
                return Confirmed.COOLDOWN;
            }
            case FULL -> {
                return Confirmed.FULL;
            }
            default -> {
                refuse(player, kind, status);
                return Confirmed.REFUSED;
            }
        }
        var from = from(player, use.config(), kind).filter(station -> station.id().equals(quote.fromId()));
        if (from.isEmpty()) {
            return Confirmed.AWAY;
        }
        var option = use.config().taxi().destinations(use.config().network(), kind, from.get()).stream()
                .filter(each -> each.station().id().equals(quote.toId())).findFirst();
        if (option.isEmpty()) {
            return Confirmed.GONE;
        }
        if (option.get().fare().orElseThrow() != quote.fare()) {
            return Confirmed.FARE_CHANGED;
        }
        if (TripPolicy.fundsCheck(quote.fare(), balance(player)).isPresent()) {
            events.record(player, TransitUse.EVENT_REFUSED, "taxi_" + TripMessages.key(Refusal.INSUFFICIENT_FUNDS));
            return Confirmed.NO_FUNDS;
        }
        if (!rides.request(player, kind, from.get(), option.get())) {
            return Confirmed.FULL;
        }
        forget(player);
        return Confirmed.CALLED;
    }

    private TripDecision decide(Player player, TaxiKind kind, Station from, String destinationId) {
        return new TripPolicy(use.config()).decideTaxi(kind, from, destinationId, activeStates.apply(player));
    }

    public void cancel(Player player) {
        if (rides == null) {
            messages.send(player, "transit-use.taxi.not-called");
        } else {
            rides.cancel(player);
        }
        seen.remove(player.getUniqueId());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        forget(event.getPlayer());
    }
}
