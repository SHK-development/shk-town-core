package kr.shkworld.shktown.service.transit;

import io.papermc.paper.datacomponent.DataComponentTypes;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.function.Supplier;
import kr.shkworld.shktown.command.TransitCommand;
import kr.shkworld.shktown.core.location.Zone;
import kr.shkworld.shktown.message.Messages;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 버스·택시 안과 기차를 기다리는 동안의 제한 (TRANSIT-REQ-086), 정류장·역의 PvP 보호구역 (081).
 *
 * <p>타고 있는 동안에는 음식과 회복 아이템만 쓸 수 있고 공격, 설치, 다른 사람과의 거래, 직접 친 명령어를 막는다. 걷기와 점프는 막지
 * 않는다. 하차벨, 노선도, 개찰구({@link TransitClicks})는 아이템을 들고 눌러도 되고 손에 든 것만 쓰이지 않는다. 다른 기능이 먼저
 * 반응하지 않게 가장 먼저 판정한다.
 */
public final class TransitRules implements Listener {
    /** 다른 사람을 공격할 수 없는 구역의 종류 (/shkmap setzone). train은 기차 개찰구와 대기 구역이다. */
    private static final Set<String> SAFE_KINDS = Set.of("transit_safe", "train");
    /** 같은 안내를 다시 보내기까지의 틱. */
    private static final int NOTICE_TICKS = 40;

    private final Messages messages;
    private final Predicate<Player> aboard;
    private final Predicate<ItemStack> healing;
    private final BiPredicate<Player, Block> fixture;
    private final Supplier<List<Zone>> zones;
    private final Set<String> commands = new HashSet<>();
    private final Map<UUID, Integer> noticed = new HashMap<>();

    /**
     * @param aboard  버스·택시 안이거나 기차를 기다리는가
     * @param healing 회복 아이템인가
     * @param fixture 하차벨, 노선도, 개찰구처럼 타고 있는 동안 누르는 블록인가
     * @param zones   등록된 구역
     */
    public TransitRules(JavaPlugin plugin, Messages messages, Predicate<Player> aboard, Predicate<ItemStack> healing,
                        BiPredicate<Player, Block> fixture, Supplier<List<Zone>> zones) {
        this.messages = messages;
        this.aboard = aboard;
        this.healing = healing;
        this.fixture = fixture;
        this.zones = zones;
        var command = plugin.getCommand(TransitCommand.NAME);
        if (command != null) {
            commands.add(command.getName());
            commands.addAll(command.getAliases());
        }
    }

    private void refuse(Player player, Cancellable event, String key) {
        event.setCancelled(true);
        int now = player.getServer().getCurrentTick();
        var last = noticed.get(player.getUniqueId());
        if (last == null || now - last >= NOTICE_TICKS) {
            noticed.put(player.getUniqueId(), now);
            messages.send(player, "transit-use.rules." + key);
        }
    }

    // --- 타고 있는 동안 ---

    @EventHandler(priority = EventPriority.LOWEST)
    public void onUse(PlayerInteractEvent event) {
        if (event.getAction() != Action.PHYSICAL && event.getItem() != null && aboard.test(event.getPlayer())
                && !allowed(event.getItem())) {
            if (event.getAction() == Action.RIGHT_CLICK_BLOCK && fixture.test(event.getPlayer(), event.getClickedBlock())) {
                event.setUseItemInHand(Event.Result.DENY); // 휴대폰을 든 채 벨을 눌러도 버튼은 눌리고 안내는 하지 않는다
                return;
            }
            refuse(event.getPlayer(), event, "item");
        }
    }

    /** 먹고 마시는 것과 회복 아이템. 먹으면 순간이동하는 후렴과는 이동권으로 본다. */
    private boolean allowed(ItemStack item) {
        return item.getType() != Material.CHORUS_FRUIT && item.hasData(DataComponentTypes.CONSUMABLE) || healing.test(item);
    }

    /** 사람에게 하는 우클릭은 거래와 처치 제안이다. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onEntity(PlayerInteractEntityEvent event) {
        if (aboard.test(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPlace(BlockPlaceEvent event) {
        if (aboard.test(event.getPlayer())) {
            refuse(event.getPlayer(), event, "item");
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBreak(BlockBreakEvent event) {
        if (aboard.test(event.getPlayer())) {
            refuse(event.getPlayer(), event, "item");
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        var player = event.getPlayer();
        if (!player.hasPermission("shktown.transit.admin") && aboard.test(player) && !commands.contains(name(event.getMessage()))) {
            refuse(player, event, "command");
        }
    }

    /** {@code /shktown:교통 하차}에서 {@code 교통}. */
    static String name(String message) {
        var word = message.substring(message.startsWith("/") ? 1 : 0).split(" ", 2)[0];
        return word.substring(word.indexOf(':') + 1);
    }

    // --- 공격 ---

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onAttack(EntityDamageByEntityEvent event) {
        if (!(event.getDamageSource().getCausingEntity() instanceof Player attacker) || attacker.equals(event.getEntity())) {
            return;
        }
        if (aboard.test(attacker)) {
            refuse(attacker, event, "attack");
        } else if (event.getEntity() instanceof Player victim && (aboard.test(victim) || safe(victim) || safe(attacker))) {
            refuse(attacker, event, "safe-zone");
        }
    }

    private boolean safe(Player player) {
        var at = player.getLocation();
        var world = at.getWorld().getName();
        return zones.get().stream().anyMatch(zone -> SAFE_KINDS.contains(zone.kind())
                && zone.contains(world, at.getBlockX(), at.getBlockY(), at.getBlockZ()));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        noticed.remove(event.getPlayer().getUniqueId());
    }
}
