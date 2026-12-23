package kr.shkworld.shktown.listener.profile;

import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event.Result;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.plugin.java.JavaPlugin;

import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * 웅크리고 사람을 우클릭하면 프로필을 연다 (PROFILE-REQ-001·008). 사람에게 쓰는 물건을 들고 있거나 다른 기능이 우클릭을 썼으면 열지 않는다.
 *
 * <p>게임이 사람을 누를 수 있는 거리는 3블록이다. 그보다 멀면 물건을 들었을 때는 물건을 쓴 신호로, 빈손일 때는 웅크린 동안만 누르는
 * 거리를 늘려서 알아낸다. 늘린 거리로는 때릴 수 없다.
 */
public final class ProfileOpener implements Listener {
    private static final double RAY_SIZE = 0.1;

    private final JavaPlugin plugin;
    private final ProfileMenu menu;
    /** 사람에게 쓰는 물건인가. */
    private final Predicate<ItemStack> usedOnPeople;
    private final NamespacedKey reach;
    /** 가까운 사람을 눌러 프로필을 연 틱. 클라이언트는 같은 우클릭으로 손에 든 물건을 쓴 신호도 보낸다. */
    private final Map<UUID, Integer> opened = new HashMap<>();
    /** 손에 든 물건을 쓰지 않게 막아 둔 우클릭과, 그때 블록 쪽의 상태. */
    private PlayerInteractEvent yielded;
    private Result blockUse;

    public ProfileOpener(JavaPlugin plugin, ProfileMenu menu, Predicate<ItemStack> usedOnPeople) {
        this.plugin = plugin;
        this.menu = menu;
        this.usedOnPeople = usedOnPeople;
        this.reach = new NamespacedKey(plugin, "profile_reach");
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntity(PlayerInteractEntityEvent event) {
        var player = event.getPlayer();
        if (event.getHand() == EquipmentSlot.HAND && player.isSneaking() && event.getRightClicked() instanceof Player target
                && open(player, target)) {
            opened.put(player.getUniqueId(), plugin.getServer().getCurrentTick());
            event.setCancelled(true);
        }
    }

    /** 방금 프로필을 연 우클릭이면 손에 든 물건은 쓰지 않는다. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onSameClick(PlayerInteractEvent event) {
        if (event.getAction().isRightClick() && justOpened(event.getPlayer())) {
            event.setUseInteractedBlock(Result.DENY);
            event.setUseItemInHand(Result.DENY);
        }
    }

    private boolean justOpened(Player player) {
        var tick = opened.get(player.getUniqueId());
        return tick != null && plugin.getServer().getCurrentTick() - tick <= 1;
    }

    /** 이 우클릭은 프로필을 여는 것이다. 휴대폰처럼 먼저 반응하는 물건과, 사람 뒤에 있는 작업대나 자판기가 양보한다. */
    public boolean claims(Player player) {
        return justOpened(player) || player.isSneaking() && !held(player.getInventory().getItemInMainHand(), player)
                && aimed(player).filter(target -> allowed(player, target)).isPresent();
    }

    /**
     * 확장권이나 자격증처럼 우클릭하면 바로 쓰이는 물건(HIGH에서 처리)은 프로필을 열 우클릭이면 쓰지 않는다. 내구도가 있는 도구는
     * 생산 노드처럼 바라보는 것에 먼저 쓴다.
     */
    @EventHandler(priority = EventPriority.NORMAL)
    public void beforeUse(PlayerInteractEvent event) {
        yielded = null;
        if (event.getItem() != null && farClick(event) && !durable(event.getItem()) && claims(event.getPlayer())) {
            yielded = event;
            blockUse = event.useInteractedBlock();
            event.setUseItemInHand(Result.DENY);
        }
    }

    /** 3블록보다 먼 사람은 물건을 허공이나 뒤의 블록에 쓴 것으로 온다. 뒤의 블록이 이 우클릭을 썼으면 열지 않는다. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onUse(PlayerInteractEvent event) {
        boolean open = event == yielded ? event.useInteractedBlock() == blockUse : farClick(event);
        yielded = null;
        if (!open) {
            return;
        }
        var player = event.getPlayer();
        aimed(player).filter(target -> open(player, target)).ifPresent(target -> event.setCancelled(true));
    }

    private static boolean durable(ItemStack item) {
        return item.getType().getMaxDurability() > 0 || item.getItemMeta() instanceof Damageable meta && meta.hasMaxDamage();
    }

    private static boolean farClick(PlayerInteractEvent event) {
        var player = event.getPlayer();
        return event.getHand() == EquipmentSlot.HAND && event.getAction().isRightClick() && player.isSneaking()
                && event.useItemInHand() != Result.DENY && !held(event.getItem(), player);
    }

    /** 바라보는 사람. 벽 너머는 보지 않는다. */
    private Optional<Player> aimed(Player player) {
        var eye = player.getEyeLocation();
        var hit = player.getWorld().rayTrace(eye, eye.getDirection(), menu.range(), FluidCollisionMode.NEVER, true, RAY_SIZE,
                entity -> !entity.equals(player) && entity instanceof Player other && real(player, other));
        return hit != null && hit.getHitEntity() instanceof Player target ? Optional.of(target) : Optional.empty();
    }

    /** 먹거나 당기는 것처럼 누르고 있어야 하는 물건은 멀리 있는 사람 때문에 막지 않는다. */
    private static boolean held(ItemStack item, Player player) {
        return item != null && item.getMaxItemUseDuration(player) > 0;
    }

    private boolean open(Player player, Player target) {
        if (!allowed(player, target)) {
            return false;
        }
        menu.open(player, target);
        return true;
    }

    private boolean allowed(Player player, Player target) {
        return real(player, target) && player.getGameMode() != GameMode.SPECTATOR && menu.near(player, target)
                && !usedOnPeople.test(player.getInventory().getItemInMainHand());
    }

    /** NPC도 플레이어 모습이다. 접속해 있고 보이는 사람만 센다. */
    private boolean real(Player viewer, Entity entity) {
        return entity.equals(plugin.getServer().getPlayer(entity.getUniqueId())) && viewer.canSee(entity)
                && ((Player) entity).getGameMode() != GameMode.SPECTATOR;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        opened.remove(event.getPlayer().getUniqueId());
    }

    // ---------------------------------------------------------------- 빈손으로 누르는 거리

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSneak(PlayerToggleSneakEvent event) {
        reach(event.getPlayer(), event.isSneaking() && event.getPlayer().getInventory().getItemInMainHand().isEmpty());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHeld(PlayerItemHeldEvent event) {
        var next = event.getPlayer().getInventory().getItem(event.getNewSlot());
        reach(event.getPlayer(), event.getPlayer().isSneaking() && (next == null || next.isEmpty()));
    }

    private void reach(Player player, boolean longer) {
        var attribute = player.getAttribute(Attribute.ENTITY_INTERACTION_RANGE);
        if (attribute == null) {
            return;
        }
        attribute.removeModifier(reach);
        double more = menu.range() - attribute.getValue();
        if (longer && more > 0) {
            attribute.addTransientModifier(new AttributeModifier(reach, more, AttributeModifier.Operation.ADD_NUMBER));
        }
    }

    /** 늘린 거리에 있는 것은 때리지 못한다. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onAttack(PrePlayerAttackEntityEvent event) {
        var attribute = event.getPlayer().getAttribute(Attribute.ENTITY_INTERACTION_RANGE);
        var modifier = attribute == null ? null : attribute.getModifier(reach);
        if (modifier == null) {
            return;
        }
        double normal = attribute.getValue() - modifier.getAmount();
        if (distance(event.getPlayer(), event.getAttacked()) > normal) {
            event.setCancelled(true);
        }
    }

    /** 눈에서 몸까지 가장 가까운 거리. */
    static double distance(Player player, Entity entity) {
        var eye = player.getEyeLocation().toVector();
        var box = entity.getBoundingBox();
        var nearest = new org.bukkit.util.Vector(Math.clamp(eye.getX(), box.getMinX(), box.getMaxX()),
                Math.clamp(eye.getY(), box.getMinY(), box.getMaxY()), Math.clamp(eye.getZ(), box.getMinZ(), box.getMaxZ()));
        return eye.distance(nearest);
    }
}
