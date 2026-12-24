package kr.shkworld.shktown.listener.world;

import io.papermc.paper.event.player.PlayerOpenSignEvent;
import java.util.Set;
import java.util.function.UnaryOperator;
import kr.shkworld.shktown.message.Messages;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Hanging;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;

/**
 * 월드 보호 (개발자 결정 2026-12-21): 정한 월드(알파 1섬·2섬)에서 일반 유저가 맵을 바꾸지 못하게 한다.
 * 막는 것: 블록 설치·파괴, 양동이, 불 붙이기, 도구로 바꾸기(도끼 껍질 벗기기·괭이 경작·삽 길 만들기·뼛가루), 경작지 밟기,
 * 그림·아이템 액자·갑옷 거치대 설치·파괴·조작(화살 같은 투사체 포함), CraftEngine 가구 설치·파괴({@link FurnitureBuildGuard}).
 * 이미 있는 표지판의 글·색 고치기({@link SignEdits}).
 * 폭발은 누가 일으켰든(운영진 포함) 블록·액자·거치대를 부수지 못한다.
 * 막지 않는 것: 우클릭 상호작용(채집 노드·자판기·상점·NPC·작업대·문), 농사 구역(농사 규칙이 본인 농지만 허용, FarmingListener).
 * 운영진은 {@value #BYPASS}(기본 OP)로 예외. CraftEngine 커스텀 블록은 BlockPlaceEvent·BlockBreakEvent로도 온다.
 */
public final class WorldBuildGuard implements Listener {
    public static final String BYPASS = "shktown.world.build";
    static final String DENIED = "world-protection.denied";
    static final String SIGN_DENIED = "world-protection.sign-denied";

    /** 이 보호를 적용하지 않는 구역 (농사 구역). */
    @FunctionalInterface
    public interface Area {
        boolean contains(String world, int x, int y, int z);
    }

    /** 논리 월드 이름(locations.yml worlds의 키, 예: island1). 실제 이름은 이벤트 때마다 {@link #realWorld}로 푼다. */
    private Set<String> worlds;
    /** 논리 이름 → 실제 월드 이름 (LocationRegistry.realWorld). locations.yml을 다시 읽으면 바뀐 대응을 바로 따른다. */
    private final UnaryOperator<String> realWorld;
    private final Area exempt;
    private final Messages messages;

    public WorldBuildGuard(Set<String> worlds, UnaryOperator<String> realWorld, Area exempt, Messages messages) {
        this.worlds = Set.copyOf(worlds);
        this.realWorld = realWorld;
        this.exempt = exempt;
        this.messages = messages;
    }

    /** 다시 읽기(/shktown reload config). 비어 있으면 아무 월드도 막지 않는다. */
    public void reload(Set<String> worlds) {
        this.worlds = Set.copyOf(worlds);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (denied(event.getPlayer(), event.getBlock())) {
            event.setCancelled(true);
        }
    }

    /** 여러 칸 설치(침대·문)도 BlockMultiPlaceEvent가 이 이벤트의 하위라 함께 막힌다. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (denied(event.getPlayer(), event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        if (denied(event.getPlayer(), event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent event) {
        if (denied(event.getPlayer(), event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onIgnite(BlockIgniteEvent event) {
        if (event.getPlayer() != null && denied(event.getPlayer(), event.getBlock())) {
            event.setCancelled(true);
        }
    }

    /**
     * 우클릭 상호작용 자체는 두고, 손에 든 도구로 블록을 바꾸는 것만 막는다(setUseItemInHand). 경작지 밟기는 블록을 막는다.
     * 채집 노드(ResourceNodeListener)는 ignoreCancelled 없이 시선으로 판정하므로 영향받지 않는다.
     * 도구를 든 채 문·작업대 같은 상호작용 블록이나 그 도구로 바뀌지 않는 블록을 우클릭하면 막을 것이 없으므로 거절 문구를 띄우지 않는다.
     */
    @EventHandler(priority = EventPriority.LOW)
    public void onInteract(PlayerInteractEvent event) {
        var block = event.getClickedBlock();
        if (block == null) {
            return;
        }
        if (event.getAction() == Action.PHYSICAL) {
            if (block.getType() == Material.FARMLAND && denied(event.getPlayer(), block, false)) {
                event.setUseInteractedBlock(Event.Result.DENY);
            }
            return;
        }
        if (SignEdits.restyles(event) && event.useInteractedBlock() != Event.Result.DENY && signDenied(event.getPlayer(), block)) {
            event.setUseInteractedBlock(Event.Result.DENY);
            event.setUseItemInHand(Event.Result.DENY);
            return;
        }
        if (event.getAction() == Action.RIGHT_CLICK_BLOCK && reshapes(event.getItem())
                && event.useItemInHand() != Event.Result.DENY
                && denied(event.getPlayer(), block, changes(event.getItem().getType(), block.getType())
                        && toolWouldApply(block.getType().isInteractable(), event.getPlayer().isSneaking()))) {
            event.setUseItemInHand(Event.Result.DENY);
        }
    }

    /** 표지판 편집 창. 창이 열리지 않으므로 글을 다 쓴 뒤 거절당하지 않는다. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onSignOpen(PlayerOpenSignEvent event) {
        if (SignEdits.opensEditor(event) && signDenied(event.getPlayer(), event.getSign().getBlock())) {
            event.setCancelled(true);
        }
    }

    /** 편집 창을 거치지 않거나 창을 연 뒤 보호가 켜진 경우까지 글 저장을 막는다. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onSignChange(SignChangeEvent event) {
        if (signDenied(event.getPlayer(), event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onHangingPlace(HangingPlaceEvent event) {
        if (event.getPlayer() != null && denied(event.getPlayer(), event.getBlock())) {
            event.setCancelled(true);
        }
    }

    /** 폭발은 블록을 부수지 않고 피해·소리만 남긴다. 농사 구역은 FarmingListener가 뺀다. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        event.blockList().removeIf(this::guarded);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        event.blockList().removeIf(this::guarded);
    }

    /** 그림·액자가 사람(투사체 포함)이나 폭발로 떨어지는 것. 받침 블록이 없어진 경우 등은 그대로 둔다. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onHangingBreak(HangingBreakEvent event) {
        var remover = event instanceof HangingBreakByEntityEvent byEntity ? responsible(byEntity.getRemover()) : null;
        if (breaks(remover, event.getCause() == HangingBreakEvent.RemoveCause.EXPLOSION, event.getEntity().getLocation())) {
            event.setCancelled(true);
        }
    }

    /** 액자에서 아이템 빼기, 갑옷 거치대 부수기 (때리기·투사체·폭발). */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onDecorationDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Hanging) && !(event.getEntity() instanceof ArmorStand)) {
            return;
        }
        var attacker = event instanceof EntityDamageByEntityEvent byEntity ? responsible(byEntity.getDamager()) : null;
        var explosion = event.getCause() == EntityDamageEvent.DamageCause.ENTITY_EXPLOSION
                || event.getCause() == EntityDamageEvent.DamageCause.BLOCK_EXPLOSION;
        if (breaks(attacker, explosion, event.getEntity().getLocation())) {
            event.setCancelled(true);
        }
    }

    /** 아이템 액자 돌리기·넣기. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onHangingUse(PlayerInteractEntityEvent event) {
        if (event.getRightClicked() instanceof Hanging && denied(event.getPlayer(), event.getRightClicked().getLocation())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onEntityPlace(EntityPlaceEvent event) {
        if (event.getEntity() instanceof ArmorStand && event.getPlayer() != null
                && denied(event.getPlayer(), event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onArmorStand(PlayerArmorStandManipulateEvent event) {
        if (denied(event.getPlayer(), event.getRightClicked().getLocation())) {
            event.setCancelled(true);
        }
    }

    /** 블록 모양을 바꾸는 손 도구: 도끼(껍질 벗기기·산화 제거), 괭이(경작), 삽(길), 뼛가루(풀·꽃 번식). */
    private static boolean reshapes(ItemStack item) {
        if (item == null) {
            return false;
        }
        var type = item.getType();
        return Tag.ITEMS_AXES.isTagged(type) || Tag.ITEMS_HOES.isTagged(type) || Tag.ITEMS_SHOVELS.isTagged(type)
                || type == Material.BONE_MEAL;
    }

    /** {@link #reshapes}인 도구가 이 블록의 모양을 바꾸는가. 돌처럼 바뀌지 않는 블록은 우클릭해도 아무 일이 없다. */
    static boolean changes(Material tool, Material block) {
        var name = block.name();
        if (tool.name().endsWith("_AXE")) {
            boolean wood = name.endsWith("_LOG") || name.endsWith("_WOOD") || name.endsWith("_HYPHAE")
                    || block == Material.CRIMSON_STEM || block == Material.WARPED_STEM || block == Material.BAMBOO_BLOCK;
            boolean copper = name.contains("COPPER") && (name.startsWith("WAXED_") || name.contains("EXPOSED_")
                    || name.contains("WEATHERED_") || name.contains("OXIDIZED_"));
            return wood && !name.startsWith("STRIPPED_") || copper;
        }
        if (tool.name().endsWith("_HOE") || tool.name().endsWith("_SHOVEL")) {
            return switch (block) {
                case GRASS_BLOCK, DIRT, COARSE_DIRT, ROOTED_DIRT -> true;
                case DIRT_PATH -> tool.name().endsWith("_HOE");
                case PODZOL, MYCELIUM -> tool.name().endsWith("_SHOVEL");
                default -> false;
            };
        }
        return true; // 뼛가루: 풀·꽃·묘목 등 대상이 많아 가리지 않는다
    }

    /** 바닐라 규칙: 상호작용 블록을 웅크리지 않고 우클릭하면 블록이 쓰이고 손의 도구는 쓰이지 않는다. */
    static boolean toolWouldApply(boolean interactableBlock, boolean sneaking) {
        return sneaking || !interactableBlock;
    }

    /** 때린 사람. 화살·눈덩이 같은 투사체는 쏜 사람으로 본다. 사람이 아니면 null. */
    static Player responsible(Entity damager) {
        var source = damager instanceof Projectile projectile ? projectile.getShooter() : damager;
        return source instanceof Player player ? player : null;
    }

    /** 장식 엔티티를 부수는 것을 막을 것인가. 폭발은 누가 일으켰든 막고, 사람이 부수는 것은 블록과 같은 규칙이다. */
    private boolean breaks(Player player, boolean explosion, Location location) {
        return explosion ? guarded(location.getBlock()) : player != null && denied(player, location);
    }

    /** 보호 월드의 농사 구역 밖인가 (사람과 무관한 파괴용). */
    private boolean guarded(Block block) {
        var world = block.getWorld().getName();
        return protects(world) && !exempt.contains(world, block.getX(), block.getY(), block.getZ());
    }

    boolean denied(Player player, Location location) {
        return location.getWorld() != null
                && denied(player, location.getWorld().getName(), location.getBlockX(), location.getBlockY(), location.getBlockZ(), true);
    }

    private boolean denied(Player player, Block block) {
        return denied(player, block, true);
    }

    private boolean denied(Player player, Block block, boolean notify) {
        return denied(player, block.getWorld().getName(), block.getX(), block.getY(), block.getZ(), notify);
    }

    private boolean signDenied(Player player, Block block) {
        var denied = denied(player, block, false);
        if (denied) {
            player.sendActionBar(messages.get(SIGN_DENIED));
        }
        return denied;
    }

    /** 실제 월드 이름이 보호 대상(논리 이름을 실제 이름으로 푼 것)인가. 대상은 몇 개뿐이라 매번 푼다. */
    private boolean protects(String world) {
        for (var logical : worlds) {
            if (realWorld.apply(logical).equals(world)) {
                return true;
            }
        }
        return false;
    }

    /** 보호 월드이고, 농사 구역 밖이며, 운영진이 아니면 막는다. 막을 때 액션바로 알린다(밟기는 알리지 않는다). */
    private boolean denied(Player player, String world, int x, int y, int z, boolean notify) {
        if (!protects(world) || exempt.contains(world, x, y, z) || player.hasPermission(BYPASS)) {
            return false;
        }
        if (notify) {
            player.sendActionBar(messages.get(DENIED));
        }
        return true;
    }
}
