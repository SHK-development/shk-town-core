package kr.shkworld.shktown.listener.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.papermc.paper.event.player.PlayerOpenSignEvent;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import kr.shkworld.shktown.core.location.LocationRegistry;
import kr.shkworld.shktown.message.Messages;
import org.bukkit.ExplosionResult;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Creeper;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.hanging.HangingBreakEvent.RemoveCause;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.junit.jupiter.api.Test;

/** 월드 보호 (개발자 결정 2026-12-21): 보호 월드에서 일반 유저의 설치·파괴만 막고, 운영진·다른 월드·농사 구역은 둔다. */
class WorldBuildGuardTest {
    /** 농사 구역: island1 의 x 100~110. */
    private static final WorldBuildGuard.Area FARM = (world, x, y, z) -> world.equals("island1") && x >= 100 && x <= 110;

    private final WorldBuildGuard guard = new WorldBuildGuard(Set.of("island1", "island2"), name -> name, FARM, Messages.defaults());

    /** 설정은 논리 이름이다: 25565처럼 island1 → 실제 playtest면 playtest가 보호되고, 논리 이름과 같은 실제 월드는 보호되지 않는다. */
    @Test
    void logicalWorldNamesResolveToRealWorlds() {
        // 25565 locations.yml과 같은 대응: worlds: {island1: playtest, island2: island2, city: playtest}
        var registry = LocationRegistry.parse(Map.of("island1", "playtest", "island2", "island2", "city", "playtest"),
                Map.of(), Map.of(), name -> true);
        var mapped = new WorldBuildGuard(Set.of("island1", "island2"), registry::realWorld, (world, x, y, z) -> false,
                Messages.defaults());
        var user = new FakePlayer(false);
        var island1 = new BlockBreakEvent(block("playtest", 0, 64, 0, Material.STONE), user.proxy);
        mapped.onBreak(island1);
        assertTrue(island1.isCancelled(), "1섬(실제 playtest)도 막는다");
        var island2 = new BlockBreakEvent(block("island2", 0, 64, 0, Material.STONE), user.proxy);
        mapped.onBreak(island2);
        assertTrue(island2.isCancelled());
        var unmapped = new BlockBreakEvent(block("island1", 0, 64, 0, Material.STONE), user.proxy);
        mapped.onBreak(unmapped);
        assertFalse(unmapped.isCancelled(), "논리 이름과 같은 이름의 다른 실제 월드는 대상이 아니다");
    }

    @Test
    void normalPlayersCannotBreakOrPlaceInProtectedWorlds() {
        var user = new FakePlayer(false);
        var broken = new BlockBreakEvent(block("island1", 0, 64, 0, Material.STONE), user.proxy);
        guard.onBreak(broken);
        assertTrue(broken.isCancelled());

        var placed = place(block("island2", 5, 64, 5, Material.STONE), user);
        guard.onPlace(placed);
        assertTrue(placed.isCancelled());
        assertEquals(2, user.actionBars.size(), "막을 때마다 이유를 알린다");
    }

    @Test
    void operatorsAndOtherWorldsAreUntouched() {
        var admin = new FakePlayer(true);
        var byAdmin = new BlockBreakEvent(block("island1", 0, 64, 0, Material.STONE), admin.proxy);
        guard.onBreak(byAdmin);
        assertFalse(byAdmin.isCancelled());

        var user = new FakePlayer(false);
        var elsewhere = new BlockBreakEvent(block("lobby", 0, 64, 0, Material.STONE), user.proxy);
        guard.onBreak(elsewhere);
        assertFalse(elsewhere.isCancelled());
        var placedElsewhere = place(block("world", 0, 64, 0, Material.STONE), user);
        guard.onPlace(placedElsewhere);
        assertFalse(placedElsewhere.isCancelled());
        assertTrue(user.actionBars.isEmpty());
        assertTrue(admin.actionBars.isEmpty());
    }

    /** 농사 구역은 농사 규칙(FarmingListener: 본인 농지만)이 맡으므로 월드 보호가 끼지 않는다. 구역 경계 바로 밖은 막는다. */
    @Test
    void farmingZoneIsLeftToFarmingRules() {
        var user = new FakePlayer(false);
        var inZone = new BlockBreakEvent(block("island1", 100, 64, 0, Material.FARMLAND), user.proxy);
        guard.onBreak(inZone);
        assertFalse(inZone.isCancelled());
        var planted = place(block("island1", 110, 65, 0, Material.WHEAT), user);
        guard.onPlace(planted);
        assertFalse(planted.isCancelled());

        var outside = new BlockBreakEvent(block("island1", 111, 64, 0, Material.FARMLAND), user.proxy);
        guard.onBreak(outside);
        assertTrue(outside.isCancelled());
        var sameCoordsOtherIsland = new BlockBreakEvent(block("island2", 100, 64, 0, Material.FARMLAND), user.proxy);
        guard.onBreak(sameCoordsOtherIsland);
        assertTrue(sameCoordsOtherIsland.isCancelled());
    }

    /** 경작지 밟기는 막되 알리지 않는다(걸을 때마다 문구가 뜨지 않게). 농사 구역 안은 FarmingListener가 막는다. */
    @Test
    void trampleIsBlockedSilently() {
        var user = new FakePlayer(false);
        var trample = new PlayerInteractEvent(user.proxy, Action.PHYSICAL, null,
                block("island1", 0, 64, 0, Material.FARMLAND), BlockFace.SELF);
        guard.onInteract(trample);
        assertEquals(Event.Result.DENY, trample.useInteractedBlock());
        assertTrue(user.actionBars.isEmpty());

        var plate = new PlayerInteractEvent(user.proxy, Action.PHYSICAL, null,
                block("island1", 0, 64, 0, Material.STONE_PRESSURE_PLATE), BlockFace.SELF);
        guard.onInteract(plate);
        assertNotEquals(Event.Result.DENY, plate.useInteractedBlock(), "압력판 같은 다른 밟기는 그대로");
    }

    /** 빈손 우클릭(자판기·상점·작업대·노드 상호작용)은 건드리지 않는다. */
    @Test
    void plainRightClickIsUntouched() {
        var user = new FakePlayer(false);
        var click = new PlayerInteractEvent(user.proxy, Action.RIGHT_CLICK_BLOCK, null,
                block("island1", 0, 64, 0, Material.CHEST), BlockFace.UP);
        guard.onInteract(click);
        assertNotEquals(Event.Result.DENY, click.useInteractedBlock());
        assertNotEquals(Event.Result.DENY, click.useItemInHand());
        assertTrue(user.actionBars.isEmpty());
    }

    /** 도구를 든 채 문·작업대를 우클릭하면 블록만 쓰이므로 거절 문구를 띄우지 않는다(QA UX 지적 2026-12-22). */
    @Test
    void denialIsShownOnlyWhenTheToolWouldReshape() {
        // Material.isInteractable은 서버 레지스트리가 있어야 해서 판정 결과(상호작용 블록인가)만 넣는다. 실제 블록 판정은 인게임 F-4.
        assertTrue(WorldBuildGuard.toolWouldApply(false, false), "통나무·흙 같은 일반 블록: 도구가 쓰인다");
        assertFalse(WorldBuildGuard.toolWouldApply(true, false), "문·작업대: 블록만 쓰인다");
        assertTrue(WorldBuildGuard.toolWouldApply(true, true), "웅크리면 상호작용 블록에도 도구가 쓰인다");
    }

    /** 벌목 도끼로 돌이나 판자를 눌러도 안내가 나오지 않는다 (프리알파 25번). */
    @Test
    void denialIsShownOnlyForBlocksTheToolChanges() {
        assertTrue(WorldBuildGuard.changes(Material.IRON_AXE, Material.OAK_LOG));
        assertTrue(WorldBuildGuard.changes(Material.IRON_AXE, Material.WAXED_COPPER_BLOCK));
        assertFalse(WorldBuildGuard.changes(Material.IRON_AXE, Material.STRIPPED_OAK_LOG));
        assertFalse(WorldBuildGuard.changes(Material.IRON_AXE, Material.STONE));
        assertFalse(WorldBuildGuard.changes(Material.IRON_AXE, Material.OAK_PLANKS));
        assertFalse(WorldBuildGuard.changes(Material.IRON_AXE, Material.GRASS_BLOCK));
        assertTrue(WorldBuildGuard.changes(Material.WOODEN_HOE, Material.DIRT));
        assertFalse(WorldBuildGuard.changes(Material.WOODEN_HOE, Material.FARMLAND));
        assertTrue(WorldBuildGuard.changes(Material.STONE_SHOVEL, Material.GRASS_BLOCK));
        assertFalse(WorldBuildGuard.changes(Material.STONE_SHOVEL, Material.SAND));
    }

    /** 갑옷 거치대·액자는 때리거나 화살로 맞혀도 부서지지 않는다. 운영진과 다른 월드는 그대로다. */
    @Test
    void decorationsSurviveHitsAndProjectiles() {
        var user = new FakePlayer(false);
        var admin = new FakePlayer(true);
        assertTrue(damaged(user.proxy, decoration(ArmorStand.class, "island1", 0), DamageCause.ENTITY_ATTACK));
        assertTrue(damaged(arrowFrom(user), decoration(ArmorStand.class, "island1", 0), DamageCause.PROJECTILE));
        assertTrue(damaged(arrowFrom(user), decoration(ItemFrame.class, "island2", 0), DamageCause.PROJECTILE));
        assertEquals(3, user.actionBars.size());
        assertFalse(damaged(admin.proxy, decoration(ArmorStand.class, "island1", 0), DamageCause.ENTITY_ATTACK));
        assertFalse(damaged(user.proxy, decoration(ArmorStand.class, "lobby", 0), DamageCause.ENTITY_ATTACK));
        assertFalse(damaged(user.proxy, fake(Creeper.class, "Creeper", (name, args) -> null), DamageCause.ENTITY_ATTACK),
                "몹·동물 공격은 건드리지 않는다");

        var shot = new HangingBreakByEntityEvent(decoration(ItemFrame.class, "island1", 0), arrowFrom(user), damageSource(), RemoveCause.ENTITY);
        guard.onHangingBreak(shot);
        assertTrue(shot.isCancelled());
        var noSupport = new HangingBreakEvent(decoration(ItemFrame.class, "island1", 0), RemoveCause.PHYSICS);
        guard.onHangingBreak(noSupport);
        assertFalse(noSupport.isCancelled(), "받침이 없어진 액자는 그대로 떨어진다");
    }

    /** 폭발은 보호 월드의 블록과 장식을 부수지 않는다. 농사 구역은 농사 규칙이, 다른 월드는 바닐라가 맡는다. */
    @Test
    void explosionsDoNotBreakTheMap() {
        var creeper = fake(Creeper.class, "Creeper", (name, args) -> null);
        var house = block("island1", 0, 64, 0, Material.STONE);
        var farm = block("island1", 100, 64, 0, Material.FARMLAND);
        var lobby = block("lobby", 0, 64, 0, Material.STONE);
        var byEntity = new EntityExplodeEvent(creeper, new Location(house.getWorld(), 0, 64, 0),
                new ArrayList<>(List.of(house, farm, lobby)), 1f, ExplosionResult.DESTROY);
        guard.onEntityExplode(byEntity);
        assertEquals(List.of(farm, lobby), byEntity.blockList());
        assertFalse(byEntity.isCancelled(), "폭발 자체(피해)는 그대로");

        var byBlock = new BlockExplodeEvent(house, house.getState(), new ArrayList<>(List.of(house, lobby)), 1f, ExplosionResult.DESTROY);
        guard.onBlockExplode(byBlock);
        assertEquals(List.of(lobby), byBlock.blockList());

        assertTrue(damaged(creeper, decoration(ArmorStand.class, "island1", 0), DamageCause.ENTITY_EXPLOSION));
        var frame = new HangingBreakByEntityEvent(decoration(ItemFrame.class, "island1", 0), creeper, damageSource(), RemoveCause.EXPLOSION);
        guard.onHangingBreak(frame);
        assertTrue(frame.isCancelled());
    }

    /** 우클릭 예외에서 표지판 고치기만 뺀다(개발자 결정 2026-12-22). 창을 열 때와 저장할 때 모두 막는다. */
    @Test
    void normalPlayersCannotEditSigns() {
        var user = new FakePlayer(false);
        var admin = new FakePlayer(true);
        assertTrue(signOpened(user, "island1", 0, PlayerOpenSignEvent.Cause.INTERACT));
        assertTrue(signSaved(user, "island2", 0));
        assertEquals(2, user.actionBars.size());
        assertNotEquals(Messages.defaults().get(WorldBuildGuard.DENIED), user.actionBars.getFirst(), "표지판 문구는 블록 문구와 다르다");

        assertFalse(signOpened(admin, "island1", 0, PlayerOpenSignEvent.Cause.INTERACT));
        assertFalse(signSaved(admin, "island1", 0));
        assertFalse(signOpened(user, "lobby", 0, PlayerOpenSignEvent.Cause.INTERACT));
        assertFalse(signOpened(user, "island1", 100, PlayerOpenSignEvent.Cause.INTERACT), "농사 구역은 농사 규칙이 맡는다");
        assertFalse(signOpened(user, "island1", 0, PlayerOpenSignEvent.Cause.PLUGIN), "플러그인이 여는 입력 창은 그대로");
        assertEquals(2, user.actionBars.size());
    }

    @Test
    void onlySignDecoratingItemsCountAsSignEdits() {
        for (var item : List.of(Material.RED_DYE, Material.INK_SAC, Material.GLOW_INK_SAC, Material.HONEYCOMB)) {
            assertTrue(SignEdits.appliesToSigns(item), item.name());
        }
        assertFalse(SignEdits.appliesToSigns(Material.STICK));
    }

    private boolean signOpened(FakePlayer player, String world, int x, PlayerOpenSignEvent.Cause cause) {
        var at = block(world, x, 64, 0, Material.OAK_SIGN);
        var sign = fake(Sign.class, "Sign", (name, args) -> name.equals("getBlock") ? at : null);
        var event = new PlayerOpenSignEvent(player.proxy, sign, Side.FRONT, cause);
        guard.onSignOpen(event);
        return event.isCancelled();
    }

    private boolean signSaved(FakePlayer player, String world, int x) {
        var event = new SignChangeEvent(block(world, x, 64, 0, Material.OAK_SIGN), player.proxy, new ArrayList<>(), Side.FRONT);
        guard.onSignChange(event);
        return event.isCancelled();
    }

    private boolean damaged(Entity damager, Entity target, DamageCause cause) {
        var event = new EntityDamageByEntityEvent(damager, target, cause, damageSource(), 1);
        guard.onDecorationDamage(event);
        return event.isCancelled();
    }

    private static DamageSource damageSource() {
        return fake(DamageSource.class, "DamageSource", (name, args) -> null);
    }

    private static Arrow arrowFrom(FakePlayer shooter) {
        return fake(Arrow.class, "Arrow", (name, args) -> name.equals("getShooter") ? shooter.proxy : null);
    }

    private static <T extends Entity> T decoration(Class<T> type, String world, int x) {
        // Location은 월드를 약한 참조로 잡으므로 월드를 여기서 붙들고 있는다 (GC되면 "World unloaded")
        var w = block(world, x, 64, 0, Material.AIR).getWorld();
        return fake(type, type.getSimpleName(), (name, args) -> name.equals("getLocation") ? new Location(w, x, 64, 0) : null);
    }

    private static BlockPlaceEvent place(Block placed, FakePlayer player) {
        var state = fake(BlockState.class, "State", (name, args) -> {
            throw new UnsupportedOperationException(name);
        });
        return new BlockPlaceEvent(placed, state, placed, null, player.proxy, true, EquipmentSlot.HAND);
    }

    private static Block block(String world, int x, int y, int z, Material type) {
        var w = fake(World.class, "World[" + world + "]", (name, args) -> switch (name) {
            case "getName" -> world;
            case "getBlockAt" -> args[0] instanceof Location at
                    ? block(world, at.getBlockX(), at.getBlockY(), at.getBlockZ(), Material.AIR) : null;
            default -> null;
        });
        return fake(Block.class, "Block[" + world + "," + x + "," + y + "," + z + "]", (name, args) -> switch (name) {
            case "getWorld" -> w;
            case "getX" -> x;
            case "getY" -> y;
            case "getZ" -> z;
            case "getType" -> type;
            case "getState" -> null;
            default -> throw new UnsupportedOperationException(name);
        });
    }

    private interface Answer {
        Object answer(String name, Object[] args);
    }

    @SuppressWarnings("unchecked")
    private static <T> T fake(Class<T> type, String label, Answer answer) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> switch (method.getName()) {
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            case "toString" -> label;
            default -> answer.answer(method.getName(), args);
        });
    }

    private static final class FakePlayer {
        final List<Object> actionBars = new ArrayList<>();
        final Player proxy;

        FakePlayer(boolean admin) {
            proxy = fake(Player.class, "Player[admin=" + admin + "]", (name, args) -> switch (name) {
                case "hasPermission" -> admin;
                case "sendActionBar" -> {
                    actionBars.add(args[0]);
                    yield null;
                }
                default -> throw new UnsupportedOperationException(name);
            });
        }
    }
}
