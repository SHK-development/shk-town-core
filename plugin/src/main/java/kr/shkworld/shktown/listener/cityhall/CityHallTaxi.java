package kr.shkworld.shktown.listener.cityhall;

import kr.shkworld.shktown.config.cityhall.CityHallTaxiSettings;
import kr.shkworld.shktown.core.cityhall.TaxiTickets;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.alpha.PlayEvents;
import kr.shkworld.shktown.service.transit.SafeTeleportMover;
import kr.shkworld.shktown.service.transit.TripFareService;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.logging.Level;

/**
 * 시청 택시권 (CITYHALL-REQ-016). 근무 중인 시청 공무원이 [시청] 택시권을 우클릭하면 택시권 1장을 쓰고 시청 대기구역으로 안전하게
 * 이동하며, 전체 채팅에 이동을 알린다. 신규 시민 안내 같은 시청 업무용이다.
 *
 * <p>순서: 규칙 판정({@link TaxiTickets}) → 택시권 1장 차감 → 안전한 이동({@link SafeTeleportMover}, 교통·경찰 이동과 같은 코드) →
 * 이동했으면 전체 알림, 이동하지 못했으면 택시권을 돌려준다. 이동 도중 접속을 끊으면 접속 종료 처리에서 택시권을 돌려준다.
 * 근무 판정({@code onDuty})은 이동권({@link CityHallHelp})과 같은 근무 노드다: 시청에서 퇴근하거나 AFK로 출근이 풀리면 쓸 수
 * 없고, 다른 기관 직원은 처음부터 쓸 수 없다.
 *
 * <p>목적지는 전입 대기와 같은 위치({@code cityhall.arrival.waiting-location}, locations.yml 지점 ref 지원)다. 설정돼 있지 않으면
 * 택시권을 쓰지 않고 안내만 한다. 주 손 이벤트만 받아 양손 중복 이벤트가 두 번 처리되지 않는다.
 */
public final class CityHallTaxi implements Listener {
    /** 안전 이동 구간 키 (로그용). */
    private static final String TARGET_ID = "cityhall-waiting";

    private final JavaPlugin plugin;
    private final Messages messages;
    private CityHallTaxiSettings settings;
    private final Predicate<Player> onDuty;
    private final SafeTeleportMover mover;
    private Location destination;
    private final TaxiTickets tickets;
    /** 알파 플레이 데이터: 택시권 사용 기록 (alpha-data.md, kind {@value #EVENT_KIND}). 연결하지 않으면 기록하지 않는다. */
    private PlayEvents events = PlayEvents.NONE;
    static final String EVENT_KIND = "cityhall_taxi";

    /** @param destination 시청 대기구역. null이면 택시권을 쓸 수 없다고 안내한다 */
    public CityHallTaxi(JavaPlugin plugin, Messages messages, CityHallTaxiSettings settings, Predicate<Player> onDuty,
                        SafeTeleportMover mover, Location destination) {
        this.plugin = plugin;
        this.messages = messages;
        this.settings = settings;
        this.onDuty = onDuty;
        this.mover = mover;
        this.destination = usable(destination);
        this.tickets = new TaxiTickets(settings.cooldownMillis());
    }

    private static Location usable(Location location) {
        return location == null || location.getWorld() == null ? null : location.clone();
    }

    /** 다음 사용부터 새 값을 쓴다. 메인 스레드. */
    public void reload(CityHallTaxiSettings next, Location nextDestination) {
        tickets.cooldown(next.cooldownMillis());
        settings = next;
        destination = usable(nextDestination);
    }

    public void playEvents(PlayEvents events) {
        this.events = Objects.requireNonNull(events);
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onUseTicket(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || event.useItemInHand() == Event.Result.DENY
                || (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK)) {
            return;
        }
        var player = event.getPlayer();
        if (!settings.ticketItem().equals(CustomItems.id(player.getInventory().getItemInMainHand()))) {
            return;
        }
        event.setCancelled(true);
        use(player);
    }

    /** 접속을 끊을 때 이동이 끝나지 않았다면 소모한 택시권을 돌려준다 (이 시점에는 인벤토리가 아직 저장 전이다). */
    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        var player = event.getPlayer();
        if (tickets.quit(player.getUniqueId())) {
            refund(player);
            plugin.getLogger().info("[시청 택시권] 이동 도중 접속 종료, 택시권을 돌려줬습니다: " + player.getName());
        }
    }

    private void use(Player player) {
        var decision = tickets.begin(player.getUniqueId(), System.currentTimeMillis(), onDuty.test(player),
                destination != null);
        if (decision instanceof TaxiTickets.Refused refused) {
            messages.show(player, switch (refused.reason()) {
                case NOT_ON_DUTY -> messages.get("cityhall.staff-only");
                case NO_DESTINATION -> messages.get("cityhall.taxi-no-destination");
                case BUSY -> messages.get("cityhall.taxi-busy");
                case COOLDOWN -> messages.get("cityhall.taxi-cooldown",
                        "seconds", Math.max(1, (refused.cooldownLeftMillis() + 999) / 1000));
            });
            return;
        }
        long token = ((TaxiTickets.Started) decision).token();
        try {
            CustomItems.take(player, new HashMap<>(Map.of(settings.ticketItem(), 1)));
        } catch (RuntimeException e) {
            tickets.finish(player.getUniqueId(), token);
            plugin.getLogger().log(Level.WARNING, "[시청 택시권] 택시권을 차감하지 못했습니다: " + player.getName(), e);
            messages.send(player, "cityhall.taxi-failed");
            return;
        }
        var target = new SafeTeleportMover.Target(TARGET_ID, destination.getWorld().getName(), destination.getX(),
                destination.getY(), destination.getZ(), destination.getYaw(), destination.getPitch());
        mover.moveTo(player, target, settings.searchRange(), move -> arrived(player, token, move));
    }

    /** [메인] 이동 결과. 접속 종료로 이미 정리된 이동은 건드리지 않는다. */
    private void arrived(Player player, long token, TripFareService.Move move) {
        if (!tickets.finish(player.getUniqueId(), token)) {
            return;
        }
        if (move instanceof TripFareService.Move.Failed failed) {
            refund(player);
            messages.send(player, SafeTeleportMover.NO_SAFE_SPOT.equals(failed.reason())
                    ? "cityhall.taxi-no-safe-spot" : "cityhall.taxi-failed");
            events.record(player, EVENT_KIND, "refund:" + failed.reason());
            return;
        }
        plugin.getServer().broadcast(messages.get("cityhall.taxi-announce", "player", player.getName()));
        events.record(player, EVENT_KIND, "moved");
    }

    /**
     * 택시권을 가방에 돌려준다. 가방이 차 있으면 떨어뜨리지 않는다: 바닥의 택시권은 퇴근·재접속 회수가 닿지 않아 누구나 주울 수 있다
     * (CITYHALL-REQ-019 거래 불가·퇴근 시 소멸, QA T1). 그때는 운영진이 대조해 수동 지급하도록 남긴다.
     */
    private void refund(Player player) {
        try {
            var ticket = CustomItems.create(settings.ticketItem(), 1);
            if (!CustomItems.canReceive(player, ticket)) {
                plugin.getLogger().severe("[시청 택시권] 가방이 차 있어 택시권을 돌려주지 못했습니다, 수동 지급 필요: "
                        + player.getName() + " (" + player.getUniqueId() + ") " + settings.ticketItem());
                messages.tell(player, "cityhall.taxi-refund-full");
                return;
            }
            CustomItems.give(player, ticket);
        } catch (RuntimeException e) {
            // 택시권 정의가 없어졌거나 인벤토리를 쓸 수 없다. 운영진이 대조할 수 있게 남긴다.
            plugin.getLogger().log(Level.SEVERE, "[시청 택시권] 택시권을 돌려주지 못했습니다, 수동 지급 필요: "
                    + player.getName() + " (" + player.getUniqueId() + ") " + settings.ticketItem(), e);
        }
    }
}
