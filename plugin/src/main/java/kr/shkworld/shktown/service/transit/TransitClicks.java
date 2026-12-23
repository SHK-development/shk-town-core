package kr.shkworld.shktown.service.transit;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import kr.shkworld.shktown.core.transit.Station;
import kr.shkworld.shktown.core.transit.TransitMode;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.entity.Hanging;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;

/**
 * 교통 우클릭: 정류장의 노선도 블록, 서 있는 버스·도착 안내판·택시 승차장 표지판({@link TransitDisplays})과, 객실의 하차벨·노선도 블록, 기차 개찰구 (TRANSIT-REQ-058~060·063·094).
 * 객실과 역은 보호된 건축물이라 다른 곳에서 우클릭을 먼저 막아도 동작해야 하므로 취소된 이벤트도 본다.
 */
public final class TransitClicks implements Listener {
    /** 누르고 있을 때 같은 우클릭이 이어지는 것을 거르는 간격(틱). */
    private static final int REPEAT_TICKS = 8;

    private final TransitUse use;
    private final TransitScreens screens;
    private final TransitDisplays displays;
    private final Predicate<Player> holdingPhone;
    private final Map<UUID, Integer> clicked = new HashMap<>();

    /** @param holdingPhone 손에 휴대폰을 들었는가. 그러면 같은 우클릭으로 휴대폰이 열리므로 휴대폰을 열라고 안내하지 않는다 */
    public TransitClicks(TransitUse use, TransitScreens screens, TransitDisplays displays, Predicate<Player> holdingPhone) {
        this.use = use;
        this.screens = screens;
        this.displays = displays;
        this.holdingPhone = holdingPhone;
    }

    @EventHandler
    public void onEntity(PlayerInteractEntityEvent event) {
        var player = event.getPlayer();
        var entity = event.getRightClicked();
        var target = displays.at(entity);
        if (target.isPresent()) {
            event.setCancelled(true);
            if (event.getHand() != EquipmentSlot.HAND || repeated(player)) {
                return;
            }
            if (target.get().station().mode() == TransitMode.TAXI) {
                if (!holdingPhone.test(player)) {
                    use.pointToPhone(player);
                }
                return;
            }
            use.focus(player, target.get().station());
            screens.open(player);
            return;
        }
        // 벽에 건 액자는 등록할 때 바라본 벽 블록으로도 찾는다
        var block = entity.getLocation().getBlock();
        if (event.getHand() == EquipmentSlot.HAND && (blockUse(player, block) || entity instanceof Hanging hanging
                && blockUse(player, block.getRelative(hanging.getAttachedFace())))) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onBlock(PlayerInteractEvent event) {
        if (event.getAction() == Action.RIGHT_CLICK_BLOCK && event.getHand() == EquipmentSlot.HAND
                && blockUse(event.getPlayer(), event.getClickedBlock())) {
            if (!Tag.BUTTONS.isTagged(event.getClickedBlock().getType())) { // 하차벨이나 노선도로 놓은 버튼은 눌리는 모습과 소리를 그대로 둔다
                event.setUseInteractedBlock(Event.Result.DENY);
            }
            event.setUseItemInHand(Event.Result.DENY);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        clicked.remove(event.getPlayer().getUniqueId());
    }

    private boolean blockUse(Player player, Block block) {
        if (cabinUse(player, block)) {
            return true;
        }
        var stop = use.stopByMap(block);
        if (stop.isPresent()) {
            if (!repeated(player)) {
                use.focus(player, stop.get());
                screens.open(player);
            }
            return true;
        }
        if (!use.gate(block)) {
            return false;
        }
        if (!repeated(player)) {
            use.boardTrain(player, block);
        }
        return true;
    }

    /** 정류장의 노선도, 타고 있는 객실의 하차벨이나 노선도, 또는 기차 개찰구인가. */
    public static boolean fixture(TransitUse use, Player player, Block block) {
        return use.gate(block) || use.stopByMap(block).isPresent() || use.buses().cabin(player)
                .filter(cabin -> contains(cabin.bells(), block) || contains(cabin.maps(), block)).isPresent();
    }

    /** @return 타고 있는 객실의 하차벨이나 노선도였으면 true */
    private boolean cabinUse(Player player, Block block) {
        var cabin = use.buses().cabin(player).orElse(null);
        if (cabin == null) {
            return false;
        }
        boolean bell = contains(cabin.bells(), block);
        if (!bell && !contains(cabin.maps(), block)) {
            return false;
        }
        if (!repeated(player)) {
            if (bell) {
                use.buses().ring(player);
            } else {
                screens.open(player);
            }
        }
        return true;
    }

    private static boolean contains(List<Station> spots, Block block) {
        return spots.stream().anyMatch(spot -> spot.isBlock(block.getWorld().getName(), block.getX(), block.getY(), block.getZ()));
    }

    private boolean repeated(Player player) {
        int now = player.getServer().getCurrentTick();
        var last = clicked.put(player.getUniqueId(), now);
        return last != null && now - last < REPEAT_TICKS;
    }
}
