package kr.shkworld.shktown.runtimetests;

import cn.superiormc.ultimateshop.managers.ConfigManager;
import cn.superiormc.ultimateshop.methods.Product.SellProductMethod;
import io.papermc.paper.datacomponent.DataComponentTypes;
import net.momirealms.customcrops.api.BukkitCustomCropsPlugin;
import net.momirealms.customcrops.api.core.BuiltInBlockMechanics;
import net.momirealms.customcrops.api.core.Registries;
import net.momirealms.customcrops.api.core.block.BreakReason;
import net.momirealms.customcrops.api.core.block.CropBlock;
import net.momirealms.customcrops.api.core.world.Pos3;
import net.momirealms.customcrops.api.event.CropPlantEvent;
import net.momirealms.craftengine.bukkit.api.BukkitAdaptor;
import net.momirealms.craftengine.bukkit.api.CraftEngineBlocks;
import net.momirealms.craftengine.bukkit.api.event.CustomBlockInteractEvent;
import net.momirealms.craftengine.bukkit.api.event.FurnitureAttemptPlaceEvent;
import net.momirealms.craftengine.bukkit.api.event.FurnitureBreakEvent;
import net.momirealms.craftengine.core.entity.player.InteractionHand;
import net.momirealms.craftengine.core.util.Key;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Creeper;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

import static kr.shkworld.shktown.runtimetests.Phases.T;

/**
 * S11 농사 (docs/specs/living/farming.md). 가짜 플레이어는 실제로 씨앗을 심을 수 없으므로 CustomCrops 3.6.58의 실제 심기 이벤트
 * {@link CropPlantEvent}를 발생시키고, 통과하면 CC API {@code placeCrop}으로 작물을 놓는다 (CC 심기 흐름의 모사). 수확은 CC
 * API {@code simulatePlayerBreakCrop}(실제 {@code CropBreakEvent} 경로)을 쓴다. 실행기가 샌드박스 farming.yml을 고친다:
 * 구역·밭 16개(world, y=-61), 콩 1분, D급 낫 추가 100%·5급 2배 100%(DEC-007 수량 확인용), 외형 동기화 2초.
 *
 * <ul>
 *   <li>{@code farming}: 기동, 아이템, 라이센스 지급, 낫·서류 구매, 서류 사용·경합, 심기 허용·거부, 수확 거부·보상·중복,
 *       DEC-007 수량, 외형 동기화, 보호, 승급, 상점, 회수, 재시작 준비, 드레인 중 거부(마지막).</li>
 *   <li>{@code after-farming}: 재시작 후 재배 기록·소유 유지, 서버 정지 중 경과 반영(오프라인 성장), 외형 따라잡기.</li>
 *   <li>{@code farming-bad}: 깨진 farming.yml(실행기가 씀). 농사만 꺼지고 CC 심기는 가드가 차단, 벌목은 동작.</li>
 * </ul>
 */
final class FarmingPhases {
    private FarmingPhases() {}

    static final String REFS = "S11 farming.md";
    static final String SICKLE = "shktown:farming_sickle_basic";
    static final String SICKLE_D = "shktown:farming_sickle_d";
    static final String DEED_1 = "shktown:farming_plot_deed_1";
    static final String DEED_2 = "shktown:farming_plot_deed_2";
    static final String SOY = "shktown:soybean";
    static final String SOY_SEED = "shktown:soybean_seeds";
    static final String TOMATO_SEED = "shktown:farming_tomato_seeds";
    static final int Y = -61;
    static final String RESTART_FILE = "farming-restart.txt";
    static final String GROUND_FILE = "farming-ground.txt";
    static final Key WET_POT = Key.of("customcrops:wet_pot");
    /** 건축에 쓰는 CraftEngine 블록의 예 (화분도 작물도 아닌 것). */
    static final Key BUILDING = Key.of("customcrops:greenhouse_glass");

    static String run(Ctx c) throws Exception {
        return switch (c.phase) {
            case "farming" -> farming(c);
            case "after-farming" -> after(c);
            case "farming-bad" -> bad(c);
            default -> throw new IllegalArgumentException("알 수 없는 단계: " + c.phase);
        };
    }

    // ---------- 좌표 (실행기 farming.yml과 같다: P0..P15) ----------

    static int plotX(int i) {
        return 1000 + 10 * (i % 8);
    }

    static int plotZ(int i) {
        return 1000 + 10 * (i / 8);
    }

    static World world() {
        return Bukkit.getWorlds().getFirst();
    }

    /** 밭 i의 작물 칸 (dx, dz). */
    static Location crop(int i, int dx, int dz) {
        return new Location(world(), plotX(i) + dx, Y + 1, plotZ(i) + dz);
    }

    static void prepareLand(Ctx c) {
        c.run(() -> {
            var w = world();
            for (int cx = 990 >> 4; cx <= 1090 >> 4; cx++) {
                for (int cz = 990 >> 4; cz <= 1030 >> 4; cz++) {
                    w.setChunkForceLoaded(cx, cz, true);
                }
            }
            for (int i = 0; i < 16; i++) {
                for (int dx = 0; dx < 5; dx++) {
                    for (int dz = 0; dz < 5; dz++) {
                        var below = w.getBlockAt(plotX(i) + dx, Y, plotZ(i) + dz);
                        if (below.getType() != Material.FARMLAND) {
                            below.setType(Material.FARMLAND);
                        }
                    }
                }
            }
        });
    }

    // ---------- 행동 모사 ----------

    static void hold(Ctx c, Bot bot, ItemStack item) {
        c.run(() -> {
            bot.player().setGameMode(GameMode.SURVIVAL);
            bot.player().getInventory().setHeldItemSlot(0);
            bot.player().getInventory().setItem(0, item);
        });
    }

    /** CC 심기 모사: 손에 든 씨앗으로 이벤트 → 통과하면 placeCrop·씨앗 1개 소모. 반환: 심었는가. */
    static boolean plant(Ctx c, Bot bot, Location at, String cropId) {
        return c.main(() -> {
            Player player = bot.player();
            var config = Registries.CROP.get(cropId);
            if (config == null) {
                throw new IllegalStateException("CC 작물 없음: " + cropId);
            }
            var hand = player.getInventory().getItemInMainHand();
            var event = new CropPlantEvent(player, hand, EquipmentSlot.HAND, at, config,
                    BuiltInBlockMechanics.CROP.createBlockState(), 0);
            Bukkit.getPluginManager().callEvent(event);
            if (event.isCancelled()) {
                return false;
            }
            BukkitCustomCropsPlugin.getInstance().getAPI().placeCrop(at, cropId, 0);
            hand.setAmount(hand.getAmount() - 1);
            return true;
        });
    }

    /**
     * DB를 직접 바꾼 등급을 실제 승급처럼 등급 변경 이벤트로 다시 읽힌다. 2b8a2f2(CORE-08)부터 지급 직후 등급 캐시를 읽으므로
     * 예전처럼 첫 심기가 "확인 중"으로 거부되지 않는다 (2026-12-16 시나리오 정정). 위치·작물 인자는 호출부 호환용이다.
     */
    static void primeGrade(Ctx c, Bot bot, Location at, String cropId) {
        c.run(() -> Bukkit.getPluginManager().callEvent(new kr.shkworld.shktown.listener.living.LicenseGradeChangedEvent(
                bot.id, kr.shkworld.shktown.core.license.LicenseType.FARMING, false)));
        c.ticks(20);
    }

    static void harvest(Ctx c, Bot bot, Location at) {
        c.run(() -> BukkitCustomCropsPlugin.getInstance().getAPI()
                .simulatePlayerBreakCrop(bot.player(), EquipmentSlot.HAND, at, BreakReason.BREAK));
        c.ticks(10);
    }

    /** CC 작물 점수 (없으면 -1). */
    static int point(Ctx c, Location at) {
        return c.main(() -> {
            var ccWorld = BukkitCustomCropsPlugin.getInstance().getWorldManager().getWorld(at.getWorld());
            var state = ccWorld.flatMap(w -> w.getBlockState(Pos3.from(at)));
            if (state.isEmpty() || !(state.get().type() instanceof CropBlock block)) {
                return -1;
            }
            return block.point(state.get());
        });
    }

    /** 새 표지판을 세우고 유저·운영진이 차례로 염료와 빈손으로 우클릭한다. 반환: 글자색이 바뀌었는지와 편집 창이 열렸는지. */
    private static String signEdits(Ctx c, Bot user, Bot staff, Location at, java.util.List<String> opened) {
        opened.clear();
        c.run(() -> {
            at.getBlock().setType(Material.OAK_SIGN, false);
            var sign = (org.bukkit.block.Sign) at.getBlock().getState();
            sign.getSide(org.bukkit.block.sign.Side.FRONT).line(0, net.kyori.adventure.text.Component.text("안내"));
            sign.getSide(org.bukkit.block.sign.Side.BACK).line(0, net.kyori.adventure.text.Component.text("안내"));
            sign.update(true, false);
        });
        try {
            var dyed = new java.util.ArrayList<Boolean>();
            for (var bot : java.util.List.of(user, staff)) {
                hold(c, bot, new ItemStack(Material.RED_DYE));
                dyed.add(c.main(() -> {
                    bot.useOn(at.getBlock());
                    var sign = (org.bukkit.block.Sign) at.getBlock().getState();
                    return java.util.Arrays.stream(org.bukkit.block.sign.Side.values())
                            .anyMatch(side -> sign.getSide(side).getColor() == org.bukkit.DyeColor.RED);
                }));
            }
            for (var bot : java.util.List.of(user, staff)) {
                hold(c, bot, null);
                c.run(() -> bot.useOn(at.getBlock()));
            }
            c.ticks(5);
            return "염료 유저=" + dyed.get(0) + " 운영진=" + dyed.get(1) + " 창=" + opened;
        } finally {
            c.run(() -> at.getBlock().setType(Material.AIR, false));
        }
    }

    /** 서류를 들고 그 칸의 경작지를 우클릭. 반환: 이벤트 취소 여부. */
    static boolean useDeed(Ctx c, Bot bot, Location at) {
        return c.main(() -> useDeedNow(bot, at));
    }

    private static boolean useDeedNow(Bot bot, Location at) {
        var block = at.getWorld().getBlockAt(at.getBlockX(), Y, at.getBlockZ());
        var event = new PlayerInteractEvent(bot.player(), Action.RIGHT_CLICK_BLOCK, bot.player().getInventory().getItemInMainHand(),
                block, BlockFace.UP, EquipmentSlot.HAND);
        Bukkit.getPluginManager().callEvent(event);
        return event.useInteractedBlock() == org.bukkit.event.Event.Result.DENY || event.isCancelled();
    }

    static long xp(Ctx c, Bot bot) {
        return c.coreScalar("SELECT experience FROM life_license_progress WHERE player_uuid = ? AND license_id = 'farming'",
                bot.id.toString());
    }

    static long owned(Ctx c, String plot) {
        return c.coreScalar("SELECT COUNT(*) FROM farm_plot_owners WHERE plot_id = ?", plot);
    }

    static long records(Ctx c, String plot) {
        return c.coreScalar("SELECT COUNT(*) FROM farm_crops WHERE plot_id = ?", plot);
    }

    /** 농사 라이센스(운영진 지급)를 받은 새 플레이어. Core DB는 실행 사이에 유지되므로 매번 새 이름을 쓴다. */
    static Bot farmer(Ctx c, String prefix, int grade, int xp) throws Exception {
        var name = prefix + Integer.toHexString(ThreadLocalRandom.current().nextInt(0x1000, 0x10000));
        var p = c.join(name);
        c.console("shklicense give " + name + " farming");
        c.await(() -> c.coreScalar("SELECT COUNT(*) FROM life_license_progress WHERE player_uuid = ? AND license_id = 'farming'",
                p.id.toString()) == 1, T);
        c.ticks(20); // 지급 직후의 등급 읽기(9급)가 끝난 뒤에 등급을 바꾼다
        Phases.setGrade(c, p, "farming", grade, xp); // 등급 변경 이벤트 발행 + 20틱 포함 (FARM-C5 등 primeGrade 없는 시나리오도 맞춤)
        c.clearInventory(p);
        return p;
    }

    /** 농지 서류 화면 값: 가진 농지 수, 다음 번호, 값, 등급, 상태. */
    private static String deedValues(Ctx c, Bot p) {
        return java.util.stream.Stream.of("plot_count", "next_slot", "next_price", "next_grade", "next_state")
                .map(key -> HealthPhases.ph(c, p.id, "farm_" + key)).collect(java.util.stream.Collectors.joining(","));
    }

    /** 서류를 사서 밭 i에 등록한다. 반환: 등록 성공. */
    static boolean claim(Ctx c, Bot p, int slot, int plot) {
        c.setBalance(p, slot == 1 ? 10_000 : 500_000);
        c.command(p, "농지 서류구매 " + slot, "샀습니다", T);
        hold(c, p, c.main(() -> firstDeed(p.player())));
        useDeed(c, p, crop(plot, 0, 0));
        return c.await(() -> owned(c, "P" + plot) == 1 && c.count(p, slot == 1 ? DEED_1 : DEED_2) == 0, T);
    }

    /** 인벤토리의 첫 농지 구매 서류 (구매자 PDC 포함) 사본. 원본은 지운다 (손에 들게 할 때 중복 방지). */
    private static ItemStack firstDeed(Player player) {
        var contents = player.getInventory().getStorageContents();
        for (int i = 0; i < contents.length; i++) {
            var stack = contents[i];
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            var key = net.momirealms.craftengine.bukkit.api.CraftEngineItems.getCustomItemId(stack);
            if (key != null && (key.toString().equals(DEED_1) || key.toString().equals(DEED_2))) {
                var copy = stack.clone();
                player.getInventory().setItem(i, null);
                return copy;
            }
        }
        return null;
    }

    // ---------- farming ----------

    static String farming(Ctx c) throws Exception {
        // 농사는 CraftEngine 아이템 로드 뒤에 켜진다 (CustomItems.afterItemsLoaded).
        c.await(() -> c.serverLog().contains("농사를 켰") || c.serverLog().contains("농사를 켜지 못했"), 90_000);
        prepareLand(c);
        c.scenario("FARM-A1-startup", REFS + " 3.1", () -> {
            var log = c.serverLog();
            boolean cc = c.main(() -> Bukkit.getPluginManager().isPluginEnabled("CustomCrops"));
            c.check("FARM-A1-startup", REFS + " 3.1", cc && log.contains("농사를 켰습니다. 농지 16개")
                            && !log.contains("농사를 켜지 못했") && !log.contains("미등록 CraftEngine 아이템"),
                    "CustomCrops=" + cc + ", 농사 켬 로그(밭 16개)");
        });

        c.scenario("FARM-A2-items", "FARMING-DEC-010", () -> {
            var info = c.main(() -> {
                var soy = Ctx.item(SOY, 1);
                var tomato = Ctx.item("shktown:farming_tomato", 1);
                var potato = Ctx.item("shktown:farming_potato", 1);
                var seed = Ctx.item(TOMATO_SEED, 1);
                boolean edible = soy.hasData(DataComponentTypes.CONSUMABLE) || tomato.hasData(DataComponentTypes.CONSUMABLE)
                        || potato.hasData(DataComponentTypes.CONSUMABLE) || potato.hasData(DataComponentTypes.FOOD);
                return edible + "/" + tomato.getType() + "/" + seed.getType() + "/" + soy.getType();
            });
            c.check("FARM-A2-not-edible", "FARMING-DEC-010", info.equals("false/PAPER/PAPER/WHEAT"),
                    "섭취 컴포넌트/토마토·씨앗·콩 재질 = " + info);
        });

        c.scenario("FARM-B1-license-grant", "FARMING-DEC-008, POL-022", () -> {
            var p = c.join("s8fm_lic" + Integer.toHexString(ThreadLocalRandom.current().nextInt(0x1000, 0x10000)));
            c.console("shklicense give " + p.name + " farming");
            c.await(() -> c.coreScalar("SELECT COUNT(*) FROM life_license_progress WHERE player_uuid = ? AND license_id = 'farming'",
                    p.id.toString()) == 1, T);
            Phases.setGrade(c, p, "farming", 9, 123);
            c.console("shklicense give " + p.name + " farming");
            c.ticks(40);
            c.check("FARM-B1-license-grant", "FARMING-DEC-008", Phases.grade(c, p, "farming") == 9 && xp(c, p) == 123,
                    "재지급 후 등급=" + Phases.grade(c, p, "farming") + " XP=" + xp(c, p) + " (진행도 유지)");
            c.setBalance(p, 100);
            var overview = c.command(p, "농사", "급 · ", T);
            var buy = c.command(p, "농사 낫구매", "구매했", T);
            c.check("FARM-B2-sickle", "FARMING-DEC-006", Ctx.has(overview, "9급 · ") && c.count(p, SICKLE) == 1
                    && c.balance(p) == 50, "/농사=" + overview + " 구매=" + buy + " 잔액=" + c.balance(p));
        });

        // POLICIES-POL-052: 100,000원 + E급 나무원목 30 + 석탄 30. 실패하면 돈·재료가 그대로, 성공하면 9급으로 발급.
        c.scenario("FARM-B3-license-buy", "POLICIES-POL-052, LICENSE-REQ-010", () -> {
            var p = c.join("s8fm_buy" + Integer.toHexString(ThreadLocalRandom.current().nextInt(0x1000, 0x10000)));
            c.clearInventory(p);
            c.give(p, "shktown:log_e", 30);
            c.give(p, "shktown:mining_coal", 29);
            c.setBalance(p, 100_000);
            // 부족 안내는 84fdf79(CORE-15)부터 항목별 보유/필요 수량이다
            var lack = c.commandAny(p, "농사 라이센스구매", T, "부족", "구매했");
            var rows = c.coreScalar("SELECT COUNT(*) FROM life_license_progress WHERE player_uuid = ? AND license_id = 'farming'",
                    p.id.toString());
            c.check("FARM-B3-buy-refused", "POLICIES-POL-052", Ctx.has(lack, "석탄 29/30") && rows == 0
                    && c.balance(p) == 100_000 && c.count(p, "shktown:log_e") == 30 && c.count(p, "shktown:mining_coal") == 29,
                    "석탄 29개: " + lack + " 행=" + rows + " 잔액=" + c.balance(p));
            c.give(p, "shktown:mining_coal", 1);
            var ok = c.commandAny(p, "농사 라이센스구매", T, "구매했", "부족");
            c.await(() -> c.coreScalar("SELECT COUNT(*) FROM life_license_progress WHERE player_uuid = ? AND license_id = 'farming'",
                    p.id.toString()) == 1, T);
            c.check("FARM-B3-buy", "POLICIES-POL-052", Ctx.has(ok, "구매했") && Phases.grade(c, p, "farming") == 9
                    && xp(c, p) == 0 && c.balance(p) == 0 && c.count(p, "shktown:log_e") == 0 && c.count(p, "shktown:mining_coal") == 0,
                    ok + " 등급=" + Phases.grade(c, p, "farming") + " 잔액=" + c.balance(p));
            c.give(p, "shktown:log_e", 30);
            c.give(p, "shktown:mining_coal", 30);
            c.setBalance(p, 100_000);
            var again = c.commandAny(p, "농사 라이센스구매", T, "이미", "구매했");
            c.check("FARM-B3-buy-owned", "POLICIES-POL-052", Ctx.has(again, "이미") && c.balance(p) == 100_000
                    && c.count(p, "shktown:log_e") == 30 && c.count(p, "shktown:mining_coal") == 30,
                    "보유 중 재구매: " + again + " 잔액=" + c.balance(p));
        });

        c.scenario("FARM-C1-deed-purchase", "FARMING-DEC-004", () -> {
            var none = c.join("s8fm_nolic" + Integer.toHexString(ThreadLocalRandom.current().nextInt(0x1000, 0x10000)));
            c.setBalance(none, 10_000);
            var refused = c.commandAny(none, "농지 서류구매 1", T, "라이센스가 필요", "샀습니다");
            var p = farmer(c, "s8fm_deed", 9, 0);
            c.setBalance(p, 20_000);
            var before = deedValues(c, p);
            var first = c.command(p, "농지 서류구매 1", "샀습니다", T);
            var dup = c.commandAny(p, "농지 서류구매 1", T, "이미 1번째 농지 구매 서류", "샀습니다");
            var second = c.commandAny(p, "농지 서류구매 2", T, "5급 이상", "샀습니다");
            c.check("FARM-C1-deed-purchase", "FARMING-DEC-004", Ctx.has(refused, "라이센스가 필요") && c.balance(none) == 10_000
                            && c.count(p, DEED_1) == 1 && c.balance(p) == 10_000 && Ctx.has(dup, "이미 1번째")
                            && Ctx.has(second, "5급 이상") && c.count(p, DEED_2) == 0,
                    "무라이센스=" + refused + " 중복=" + dup + " 둘째=" + second + " 잔액=" + c.balance(p));

            var values = deedValues(c, none) + " | " + before + " | " + deedValues(c, p);
            c.check("FARM-C1-screen", "UI 농지 서류 값", values.equals("0,1,10,000,9,grade | 0,1,10,000,9,open | 0,1,10,000,9,held"), values);

            // 다른 플레이어에게 넘어간 서류는 쓸 수 없다 (양도 불가).
            var other = farmer(c, "s8fm_take", 9, 0);
            hold(c, other, c.main(() -> firstDeed(p.player())));
            boolean otherCancelled = useDeed(c, other, crop(0, 0, 0));
            c.ticks(20);
            c.check("FARM-C2-not-transferable", "FARMING-DEC-004", otherCancelled && owned(c, "P0") == 0,
                    "타인 서류 사용 취소=" + otherCancelled + " P0 소유=" + owned(c, "P0"));
        });

        // 정상 흐름 플레이어: 밭 P0, 기본 낫
        var owner = farmer(c, "s8fm_own", 9, 0);
        c.scenario("FARM-C3-deed-use", "FARMING-REQ-002", () -> {
            c.setBalance(owner, 10_000);
            c.command(owner, "농지 서류구매 1", "샀습니다", T);
            hold(c, owner, c.main(() -> firstDeed(owner.player())));
            boolean outside = useDeed(c, owner, new Location(world(), 1095, Y + 1, 1095));
            c.ticks(20);
            int keptOutside = c.count(owner, DEED_1);
            c.run(owner::take);
            useDeed(c, owner, crop(0, 2, 2));
            c.await(() -> owned(c, "P0") == 1, T);
            c.ticks(20);
            var said = c.main(owner::take);
            var sign = new java.util.concurrent.atomic.AtomicReference<>("");
            boolean named = c.await(() -> {
                sign.set(crop(0, 2, 2).getNearbyEntitiesByType(org.bukkit.entity.TextDisplay.class, 4).stream()
                        .map(display -> net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(display.text()))
                        .toList().toString());
                return sign.get().contains(owner.name + "님의 농지");
            }, T);
            c.check("FARM-deed-notice", "프리알파 재검증 44: 구매 안내에 농지 번호가 없고 물 위에 주인 이름이 뜬다",
                    Ctx.has(said, "농지를 구매했습니다") && !Ctx.has(said, "P0") && named, "안내=" + said + " 농지 글자=" + sign.get());
            var info = c.command(owner, "농지", "2번째 농지", T);
            var again = c.commandAny(owner, "농지 서류구매 1", T, "이미 1번째 농지를 가지고", "샀습니다");
            c.check("FARM-C3-deed-use", "FARMING-REQ-002, DEC-004", outside && keptOutside == 1 && owned(c, "P0") == 1
                            && c.count(owner, DEED_1) == 0 && Ctx.has(info, "1번째 농지:") && deedValues(c, owner).startsWith("1,2,") && deedValues(c, owner).endsWith(",grade") && Ctx.has(again, "이미 1번째"),
                    "밖 사용 취소=" + outside + " 유지=" + keptOutside + " 소유=" + owned(c, "P0") + " /농지=" + info
                            + " 재구매=" + again + " 남은 서류=" + c.count(owner, DEED_1)
                            + " 화분 배치 실패 로그=" + c.serverLog().contains("농지 화분 배치 실패"));
        });

        c.scenario("FARM-C4-deed-race", "FARMING-REQ-002 (동시 등록)", () -> {
            var a = farmer(c, "s8fm_ra", 9, 0);
            var b = farmer(c, "s8fm_rb", 9, 0);
            for (var p : new Bot[]{a, b}) {
                c.setBalance(p, 10_000);
                c.command(p, "농지 서류구매 1", "샀습니다", T);
                hold(c, p, c.main(() -> firstDeed(p.player())));
            }
            // 같은 틱에 같은 밭(P2)에 사용: 캐시 확인은 둘 다 통과하고 DB(PK)가 하나만 받는다.
            c.run(() -> {
                useDeedNow(a, crop(2, 0, 0));
                useDeedNow(b, crop(2, 1, 1));
            });
            c.await(() -> owned(c, "P2") == 1 && c.count(a, DEED_1) + c.count(b, DEED_1) == 1, T);
            c.ticks(40);
            c.check("FARM-C4-deed-race", "FARMING-REQ-002", owned(c, "P2") == 1 && c.count(a, DEED_1) + c.count(b, DEED_1) == 1,
                    "P2 소유 행=" + owned(c, "P2") + " 남은 서류=" + (c.count(a, DEED_1) + c.count(b, DEED_1)) + " (진 쪽은 서류 유지)");
        });

        c.scenario("FARM-D1-plant", "FARMING-REQ-003·004", () -> {
            c.give(owner, SOY_SEED, 10);
            c.give(owner, TOMATO_SEED, 2);
            hold(c, owner, Ctx.item(SOY_SEED, 5));
            primeGrade(c, owner, crop(0, 0, 0), "soybean");
            boolean ok = plant(c, owner, crop(0, 0, 0), "soybean");
            c.await(() -> records(c, "P0") == 1, T);
            c.ticks(5);
            boolean outside = plant(c, owner, new Location(world(), 1095, Y + 1, 1095), "soybean");
            boolean farmlandLayer = plant(c, owner, new Location(world(), plotX(0) + 1, Y, plotZ(0) + 1), "soybean");
            hold(c, owner, Ctx.item(TOMATO_SEED, 1));
            boolean tomato = plant(c, owner, crop(0, 1, 0), "shk_tomato");
            var stranger = farmer(c, "s8fm_str", 9, 0);
            hold(c, stranger, Ctx.item(SOY_SEED, 1));
            c.run(() -> stranger.player().getInventory().addItem(Ctx.item(SOY_SEED, 1)));
            plant(c, stranger, crop(0, 2, 0), "soybean"); // 등급 확인 시도 (밭 소유 확인이 먼저라 바로 거부될 수도 있다)
            c.ticks(20);
            boolean strangerPlant = plant(c, stranger, crop(0, 2, 0), "soybean");
            c.check("FARM-D1-plant", "FARMING-REQ-003", ok && records(c, "P0") == 1 && point(c, crop(0, 0, 0)) == 0,
                    "내 밭 콩 심기=" + ok + " 기록=" + records(c, "P0") + " 점수=" + point(c, crop(0, 0, 0)));
            c.check("FARM-D2-plant-refused", "FARMING-REQ-003·004, DEC-002", !outside && !farmlandLayer && !tomato && !strangerPlant
                            && records(c, "P0") == 1,
                    "구역 밖=" + outside + " 경작지 층=" + farmlandLayer + " 9급 토마토=" + tomato + " 타인 밭=" + strangerPlant);
        });

        c.scenario("FARM-E1-harvest-refused", "FARMING-REQ-005", () -> {
            hold(c, owner, Ctx.item(SICKLE, 1));
            harvest(c, owner, crop(0, 0, 0));
            boolean unripeKept = point(c, crop(0, 0, 0)) >= 0 && records(c, "P0") == 1 && xp(c, owner) == 0;
            var stranger = c.bots().stream().filter(b -> b.name.startsWith("s8fm_str")).findFirst().orElseThrow();
            hold(c, stranger, Ctx.item(SICKLE, 1));
            harvest(c, stranger, crop(0, 0, 0));
            boolean strangerKept = point(c, crop(0, 0, 0)) >= 0 && records(c, "P0") == 1;
            c.check("FARM-E1-unripe", "FARMING-REQ-005", unripeKept, "덜 자란 작물 수확 거부: 작물·기록 유지, XP=" + xp(c, owner));
            c.check("FARM-E2-not-owner", "FARMING-REQ-005, DEC-002", strangerKept, "타인 수확 거부");
        });

        c.scenario("FARM-E3-harvest", "FARMING-REQ-005·006, DEC-001", () -> {
            // 샌드박스 콩은 1분. 외형은 Core 동기화(2초)로 마지막 단계까지 따라간다.
            boolean ripeVisual = c.await(() -> point(c, crop(0, 0, 0)) == 3, 90_000);
            hold(c, owner, new ItemStack(Material.IRON_HOE));
            harvest(c, owner, crop(0, 0, 0));
            boolean noSickle = point(c, crop(0, 0, 0)) == 3 && records(c, "P0") == 1;
            hold(c, owner, Ctx.item(SICKLE, 1));
            harvest(c, owner, crop(0, 0, 0));
            c.await(() -> xp(c, owner) == 5, T);
            c.ticks(10);
            int soy = c.count(owner, SOY);
            c.check("FARM-E3-visual", "FARMING-DEC-001", ripeVisual, "다 자란 뒤 외형 점수 3");
            c.check("FARM-E4-no-sickle", "FARMING-DEC-006", noSickle, "낫이 아니면 수확 거부");
            c.check("FARM-E5-harvest", "FARMING-REQ-005·006", xp(c, owner) == 5 && soy == 1 && records(c, "P0") == 0
                            && point(c, crop(0, 0, 0)) == -1,
                    "XP=" + xp(c, owner) + " 콩=" + soy + " 기록=" + records(c, "P0") + " 작물=" + point(c, crop(0, 0, 0)));
            harvest(c, owner, crop(0, 0, 0));
            c.ticks(20);
            c.check("FARM-E6-duplicate", "3.5 (중복 수확 방지)", xp(c, owner) == 5 && c.count(owner, SOY) == soy,
                    "재수확 후 XP=" + xp(c, owner) + " 콩=" + c.count(owner, SOY));
            int worn = Phases.damage(c, owner);
            c.check("WEAR-farming", "프리알파 결과 78", worn == 1, "한 번 수확한 낫이 닳은 양=" + worn);
        });

        c.scenario("FARM-visual-pace", "프리알파 45번, FARMING-DEC-001", () -> {
            // 콩 모습은 성장 시간(샌드박스 1분)을 앞서지 않는다: 1단계 20초, 2단계 40초, 다 자람 60초
            var at = crop(0, 3, 0);
            c.give(owner, SOY_SEED, 2);
            hold(c, owner, Ctx.item(SOY_SEED, 1));
            long planted = System.currentTimeMillis();
            boolean ok = plant(c, owner, at, "soybean");
            var seen = new java.util.ArrayList<String>();
            boolean ahead = false;
            int last = -2;
            while (System.currentTimeMillis() - planted < 75_000 && last != 3) {
                int point = point(c, at);
                long elapsed = System.currentTimeMillis() - planted;
                if (point != last) {
                    var look = c.main(() -> String.valueOf(BukkitCustomCropsPlugin.getInstance().getItemManager().blockID(at)));
                    seen.add(elapsed / 1000 + "초=" + point + "(" + look + ")");
                    last = point;
                }
                ahead |= point > elapsed * 3 / 60_000;
                c.sleep(500);
            }
            c.check("FARM-visual-pace", "프리알파 45번", ok && !ahead && last == 3, "심기=" + ok + " 단계=" + seen);
        });

        c.scenario("FARM-E7-amount", "FARMING-DEC-007 (낫 +1 → 2배)", () -> {
            // 샌드박스: D급 낫 추가 100%, 5급 2배 100% → 4개, 경험치는 1회분(5)
            var p = farmer(c, "s8fm_five", 5, 0);
            boolean claimed = claim(c, p, 1, 3);
            c.give(p, SOY_SEED, 2);
            hold(c, p, Ctx.item(SOY_SEED, 2));
            primeGrade(c, p, crop(3, 0, 0), "soybean");
            plant(c, p, crop(3, 0, 0), "soybean");
            c.await(() -> point(c, crop(3, 0, 0)) == 3, 90_000);
            hold(c, p, Ctx.item(SICKLE_D, 1));
            harvest(c, p, crop(3, 0, 0));
            c.await(() -> xp(c, p) == 5, T);
            c.ticks(10);
            c.check("FARM-E7-amount", "FARMING-DEC-007", claimed && c.count(p, SOY) == 4 && xp(c, p) == 5,
                    "밭=" + claimed + " 콩=" + c.count(p, SOY) + " XP=" + xp(c, p));
            // 5급은 둘째 농지 서류를 살 수 있고 쓸 수 있다.
            boolean second = claim(c, p, 2, 4);
            c.check("FARM-C5-second-plot", "FARMING-REQ-002 (둘째 5급)", second
                            && c.coreScalar("SELECT COUNT(*) FROM farm_plot_owners WHERE player_uuid = ?", p.id.toString()) == 2,
                    "둘째 농지=" + second);
        });

        c.scenario("FARM-F1-protection", "FARMING-REQ-007, DEC-002", () -> {
            var stranger = c.bots().stream().filter(b -> b.name.startsWith("s8fm_str")).findFirst().orElseThrow();
            hold(c, owner, Ctx.item(SOY_SEED, 1));
            plant(c, owner, crop(0, 4, 4), "soybean");
            c.await(() -> records(c, "P0") == 1, T);
            var result = c.main(() -> {
                var farmland = world().getBlockAt(plotX(0) + 1, Y, plotZ(0) + 1);
                var strangerBreak = new BlockBreakEvent(farmland, stranger.player());
                Bukkit.getPluginManager().callEvent(strangerBreak);
                var under = world().getBlockAt(plotX(0) + 4, Y, plotZ(0) + 4);
                var ownerUnder = new BlockBreakEvent(under, owner.player());
                Bukkit.getPluginManager().callEvent(ownerUnder);
                var ownerEmpty = new BlockBreakEvent(world().getBlockAt(plotX(0) + 3, Y, plotZ(0) + 1), owner.player());
                Bukkit.getPluginManager().callEvent(ownerEmpty);
                // 화분은 밟혀도 망가지지 않는다. 경작지로 남은 칸(화분을 깔지 못한 예전 밭)만 밟기를 막으면 된다.
                farmland.setType(Material.FARMLAND, false);
                var trample = new PlayerInteractEvent(stranger.player(), Action.PHYSICAL, null, farmland, BlockFace.SELF);
                Bukkit.getPluginManager().callEvent(trample);
                net.momirealms.craftengine.bukkit.api.CraftEngineBlocks.place(farmland.getLocation(),
                        WET_POT, false);
                var outside = new BlockBreakEvent(world().getBlockAt(900, Y, 900), stranger.player());
                Bukkit.getPluginManager().callEvent(outside);
                return strangerBreak.isCancelled() + "/" + ownerUnder.isCancelled() + "/" + ownerEmpty.isCancelled() + "/"
                        + trample.isCancelled() + "/" + outside.isCancelled();
            });
            // 구역 밖은 농사 보호가 아니라 월드 보호(POL-124, 샌드박스 island1=world)가 막는다.
            c.check("FARM-F1-protection", "FARMING-REQ-007, POL-124", result.equals("true/true/true/true/true"),
                    "타인 파괴/작물 밑 화분/주인 빈 화분/밟기/구역 밖 = " + result);
        });

        c.scenario("WORLD-guard-explosion", "POL-124 월드 보호 (농사 구역 밖, 샌드박스 island1=world)", () -> {
            // 실제 폭발을 일으켜, 폭발이 부수려던 블록이 있었고(대조) 그 블록과 갑옷 거치대가 남는지 본다.
            var attempted = new java.util.concurrent.atomic.AtomicInteger();
            var watcher = new Listener() {};
            var center = new Location(world(), 1000.5, Y + 30.5, 980.5);
            Bukkit.getPluginManager().registerEvent(EntityExplodeEvent.class, watcher, EventPriority.LOWEST,
                    (ignored, event) -> attempted.addAndGet(((EntityExplodeEvent) event).blockList().size()), c.plugin);
            var result = c.main(() -> {
                var wall = new java.util.ArrayList<org.bukkit.block.Block>();
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        var block = center.getBlock().getRelative(dx, -1, dz);
                        block.setType(Material.OAK_PLANKS, false);
                        wall.add(block);
                    }
                }
                var stand = world().spawn(center.clone().add(1, 0, 0), ArmorStand.class);
                var creeper = world().spawn(center, Creeper.class);
                try {
                    world().createExplosion(center, 4f, false, true, creeper);
                    return wall.stream().allMatch(b -> b.getType() == Material.OAK_PLANKS) + "/" + (stand.isValid() && !stand.isDead());
                } finally {
                    HandlerList.unregisterAll(watcher);
                    stand.remove();
                    creeper.remove();
                    wall.forEach(b -> b.setType(Material.AIR, false));
                }
            });
            boolean furniture = java.util.stream.Stream.of(FurnitureAttemptPlaceEvent.getHandlerList(), FurnitureBreakEvent.getHandlerList())
                    .allMatch(list -> java.util.Arrays.stream(list.getRegisteredListeners())
                            .anyMatch(r -> r.getListener().getClass().getSimpleName().equals("FurnitureBuildGuard")));
            c.check("WORLD-guard-explosion", "POL-124", attempted.get() > 0 && result.equals("true/true") && furniture,
                    "폭발 대상 블록=" + attempted.get() + " 블록/거치대 유지=" + result + " 가구 보호 등록=" + furniture);
        });

        c.scenario("WORLD-guard-tool", "프리알파 재검증 25", () -> {
            // 도끼로 바뀌지 않는 블록을 우클릭하면 안내가 없다. 껍질이 벗겨질 원목과 블록 놓기는 막고 안내한다(대조)
            var user = c.join("s8tool_user");
            var at = new Location(world(), 1000, Y + 30, 960);
            c.run(() -> {
                user.player().setGameMode(GameMode.SURVIVAL);
                user.player().teleport(at.clone().add(0.5, 1, -1.5));
                user.acknowledgeTeleport();
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -2; dz <= 1; dz++) {
                        at.clone().add(dx, 0, dz).getBlock().setType(Material.OAK_LOG, false);
                    }
                }
            });
            c.ticks(20);
            var said = new java.util.ArrayList<String>();
            var axe = Ctx.item("shktown:logging_axe_basic", 1);
            for (var step : List.of(java.util.Map.entry(axe, Material.STONE), java.util.Map.entry(axe, Material.OAK_LOG),
                    java.util.Map.entry(new ItemStack(Material.STONE, 1), Material.OAK_LOG))) {
                c.run(() -> at.getBlock().setType(step.getValue(), false));
                c.run(() -> user.player().getInventory().setItemInMainHand(step.getKey()));
                c.ticks(5);
                c.run(user::take);
                c.run(() -> user.useOn(at.getBlock()));
                c.ticks(10);
                said.add(String.valueOf(Ctx.has(c.main(user::take), "설치하거나 부술")));
            }
            var type = c.main(() -> at.getBlock().getType());
            c.check("WORLD-guard-tool", "벌목 도끼로 돌을 우클릭하면 안내가 없고, 원목은 껍질이 벗겨지지 않는다", said.equals(List.of("false", "true", "true"))
                    && type == Material.OAK_LOG, "도끼로 돌, 도끼로 원목, 블록 놓기 순서로 안내=" + said + " 블록=" + type);
        });

        c.scenario("WORLD-guard-sign", "POL-124 표지판 고치기 (농사 구역 밖·안)", () -> {
            // 실제 우클릭으로 염료 칠하기와 편집 창 열기를 시도한다. 운영진이 같은 표지판에서 되는 것을 대조로 본다.
            var user = c.join("s8sg_user");
            var staff = c.join("s8sg_staff", "shktown.world.build");
            var opened = new java.util.ArrayList<String>();
            var watcher = new Listener() {};
            Bukkit.getPluginManager().registerEvent(io.papermc.paper.event.player.PlayerOpenSignEvent.class, watcher, EventPriority.MONITOR,
                    (ignored, event) -> {
                        var open = (io.papermc.paper.event.player.PlayerOpenSignEvent) event;
                        opened.add(open.getPlayer().getName() + "=" + !open.isCancelled());
                    }, c.plugin);
            try {
                var outside = signEdits(c, user, staff, new Location(world(), 1000, Y + 30, 970), opened);
                var inside = signEdits(c, user, staff, crop(15, 0, 0).add(0, 1, 0), opened);
                var expected = "염료 유저=false 운영진=true 창=[s8sg_user=false, s8sg_staff=true]";
                boolean told = user.messages.stream().anyMatch(m -> m.contains("표지판은 고칠 수 없습니다"))
                        && user.messages.stream().anyMatch(m -> m.contains("농사 구역은 보호"));
                c.check("WORLD-guard-sign", "POL-124", outside.equals(expected) && inside.equals(expected) && told,
                        "구역 밖: " + outside + " / 농사 구역: " + inside + " / 안내=" + told);
            } finally {
                HandlerList.unregisterAll(watcher);
            }
        });

        c.scenario("FARM-F2-protect-toggle", "FARMING-REQ-007, 개인 설정(미성숙 작물 보호)", () -> {
            // 자라는 본인 작물을 실제 수확 경로(CropBreakEvent)로 부순다. 보호 켜짐=유지, /농사보호 끄기=제거, 저장값은 DB에 남는다.
            var at = crop(0, 2, 1);
            hold(c, owner, Ctx.item(SOY_SEED, 2));
            boolean planted = plant(c, owner, at, "soybean");
            c.ticks(10);
            harvest(c, owner, at);
            boolean keptOn = point(c, at) >= 0;
            var offText = c.command(owner, "농사보호 끄기", "껐습니다", T);
            boolean saved = c.await(() -> c.coreScalar("SELECT COUNT(*) FROM player_settings WHERE player_uuid = ?"
                    + " AND setting_key = 'farming.protect-unripe' AND setting_value = 'false'", owner.id.toString()) == 1, T);
            harvest(c, owner, at);
            boolean removedOff = point(c, at) < 0;
            var onText = c.command(owner, "농사보호 켜기", "켰습니다", T);
            boolean back = c.await(() -> c.coreScalar("SELECT COUNT(*) FROM player_settings WHERE player_uuid = ?"
                    + " AND setting_key = 'farming.protect-unripe' AND setting_value = 'true'", owner.id.toString()) == 1, T);
            hold(c, owner, Ctx.item(SOY_SEED, 2));
            boolean replanted = plant(c, owner, at, "soybean");
            c.ticks(10);
            harvest(c, owner, at);
            boolean keptAgain = point(c, at) >= 0;
            c.run(() -> owner.player().setSneaking(true));
            harvest(c, owner, at);
            c.run(() -> owner.player().setSneaking(false));
            boolean sneakRemoved = point(c, at) < 0;
            c.check("FARM-F2-sneak", "보호가 켜져 있어도 Shift+좌클릭으로는 덜 자란 작물을 부순다", keptAgain && sneakRemoved,
                    "그냥 부수기 유지=" + keptAgain + " Shift 제거=" + sneakRemoved);
            c.check("FARM-F2-protect-toggle", "보호 켜짐 유지 → 끄기 저장·제거 → 켜기 저장·유지",
                    planted && keptOn && saved && removedOff && back && replanted && keptAgain,
                    "심기=" + planted + " 켜짐 유지=" + keptOn + " 끄기 저장=" + saved + " 끈 뒤 제거=" + removedOff
                            + " 켜기 저장=" + back + " 다시 심기=" + replanted + " 켠 뒤 유지=" + keptAgain
                            + " 안내=" + offText + " / " + onText);
        });

        c.scenario("FARM-F3-seed-kept", "씨앗 소모 방지 버프 (core/buffs.md 15번)", () -> {
            // 시험 장비가 씨앗 소모 방지 100%를 준다. 심을 때 돌려받은 작물은 부숴도 씨앗이 다시 나오지 않아야 한다.
            var at = crop(0, 3, 1);
            c.command(owner, "농사보호 끄기", "껐습니다", T);
            c.clearInventory(owner);
            hold(c, owner, Ctx.item("shktown:facility_hardtack", 1));
            c.command(owner, "장비 착용", "착용했습니다", T);
            hold(c, owner, Ctx.item(SOY_SEED, 2));
            boolean planted = plant(c, owner, at, "soybean");
            boolean returned = c.await(() -> Ctx.count(owner.player(), SOY_SEED) == 2, T);
            harvest(c, owner, at);
            c.ticks(10);
            boolean removed = point(c, at) < 0;
            int afterKept = c.count(owner, SOY_SEED);

            c.command(owner, "장비 해제 눈", "벗었습니다", T);
            c.clearInventory(owner);
            hold(c, owner, Ctx.item(SOY_SEED, 2));
            boolean again = plant(c, owner, at, "soybean");
            c.ticks(10);
            int planting = c.count(owner, SOY_SEED);
            harvest(c, owner, at);
            boolean plain = c.await(() -> Ctx.count(owner.player(), SOY_SEED) == 2, T);
            c.check("FARM-F3-seed-kept", "방지에 성공한 작물은 부숴도 씨앗이 늘지 않고, 보통 작물은 1개를 돌려받는다",
                    planted && returned && removed && afterKept == 2 && again && planting == 1 && plain,
                    "심기=" + planted + " 방지=" + returned + " 제거=" + removed + " 부순 뒤=" + afterKept + " / 보통 심기=" + again
                            + " 심은 뒤=" + planting + " 부순 뒤 2개=" + plain);
            c.clearInventory(owner);
            c.command(owner, "농사보호 켜기", "켰습니다", T);
        });

        c.scenario("FARM-G1-promotion", "FARMING-REQ-008", () -> {
            var p = farmer(c, "s8fm_promo", 9, 2500);
            c.give(p, SOY, 30);
            c.setBalance(p, 150_000);
            c.run(() -> p.player().saveData());
            var lines = c.commandAny(p, "농사승급", 60_000, "승급했", "보류", "처리하지 못했", "부족");
            c.check("FARM-G1-promotion", "FARMING-REQ-008", Phases.grade(c, p, "farming") == 8 && c.count(p, SOY) == 0
                    && c.balance(p) == 50_000, "등급=" + Phases.grade(c, p, "farming") + " 콩=" + c.count(p, SOY) + " 잔액="
                    + c.balance(p) + " " + lines);
        });

        c.scenario("FARM-H1-shop", "FARMING-REQ-009, DEC-009", () -> {
            if (!"ALLOWED".equals(Phases.breakerState(c))) {
                var admin = c.join(Phases.ADMIN_NAME, Phases.ADMIN_PERMS);
                c.await(() -> "BLOCKED".equals(Phases.breakerState(c)) || "ALLOWED".equals(Phases.breakerState(c)), 90_000);
                long version = c.coreScalar("SELECT version FROM market_breaker");
                c.command(admin, "shkmarket reset " + version + " S8 농산물 상점 확인", "v", T);
                c.await(() -> "ALLOWED".equals(Phases.breakerState(c)), T);
            }
            var p = c.join("s8fm_shop");
            c.clearInventory(p);
            c.setBalance(p, 0);
            c.run(() -> p.player().getInventory().addItem(new ItemStack(Material.WHEAT, 5)));
            var vanilla = c.main(() -> sell(p.player(), "A"));
            double afterVanilla = c.balance(p);
            c.clearInventory(p);
            c.give(p, SOY, 1);
            var shk = c.main(() -> sell(p.player(), "A"));
            c.check("FARM-H1-shop-match", "FARMING-DEC-009", afterVanilla == 0 && shk.equals("DONE") && c.balance(p) > 0
                            && c.count(p, SOY) == 0,
                    "바닐라 밀 판매=" + vanilla + "(잔액 " + afterVanilla + ") SHK 콩 판매=" + shk + " 잔액=" + c.balance(p));
        });

        // 시연 경로(농사) 연결: 비OP 한 계정이 라이센스 구매 → 낫 구매 → 농지 서류 구매·등록 → 심기 → 수확 → 상점 판매까지 잇는다.
        // 씨앗은 채집·구매 경로 대신 지급하고, 심기·수확은 CC 이벤트 모사다. 클릭·NPC·GUI는 클라이언트 UNVERIFIED.
        c.scenario("ROUTE-farming-flow", "시연 경로 농사, POLICIES-POL-052, FARMING-REQ-002~009", () -> {
            var p = c.join("s8fm_route" + Integer.toHexString(ThreadLocalRandom.current().nextInt(0x1000, 0x10000)));
            c.clearInventory(p);
            c.give(p, "shktown:log_e", 30);
            c.give(p, "shktown:mining_coal", 30);
            c.setBalance(p, 110_050);
            var license = c.commandAny(p, "농사 라이센스구매", T, "구매했", "충족하지 못했");
            c.await(() -> c.coreScalar("SELECT COUNT(*) FROM life_license_progress WHERE player_uuid = ? AND license_id = 'farming'",
                    p.id.toString()) == 1, T);
            var sickle = c.commandAny(p, "농사 낫구매", T, "구매했", "부족");
            boolean deed = claim(c, p, 1, 9);
            boolean paid = c.balance(p) == 0;
            c.give(p, SOY_SEED, 2);
            hold(c, p, Ctx.item(SOY_SEED, 2));
            // 명령으로 산 라이센스는 등급 캐시가 이미 있어 첫 심기부터 통과한다 (SQL로 등급을 넣은 계정만 primeGrade가 필요).
            boolean planted = plant(c, p, crop(9, 0, 0), "soybean");
            c.await(() -> records(c, "P9") == 1, T);
            boolean ripe = c.await(() -> point(c, crop(9, 0, 0)) == 3, 90_000);
            hold(c, p, Ctx.item(SICKLE, 1));
            harvest(c, p, crop(9, 0, 0));
            c.await(() -> xp(c, p) == 5, T);
            c.ticks(10);
            int soy = c.count(p, SOY);
            double before = c.balance(p);
            var sold = c.main(() -> sell(p.player(), "A"));
            double after = c.balance(p);
            c.check("ROUTE-farming-flow", "시연 경로 농사", Ctx.has(license, "구매했") && Ctx.has(sickle, "구매했") && deed && paid
                            && planted && ripe && soy >= 1 && xp(c, p) == 5 && sold.equals("DONE") && after > before
                            && c.count(p, SOY) == soy - 1,
                    "라이센스=" + license + " 낫=" + sickle + " 서류 등록=" + deed + " 잔액 0=" + paid + " 심기=" + planted
                            + " 다 자람=" + ripe + " 콩=" + soy + " XP=" + xp(c, p) + " 판매=" + sold + " 잔액 " + before + "→" + after);
        });

        c.scenario("FARM-I1-revoke", "FARMING-DEC-013", () -> {
            var p = farmer(c, "s8fm_rev", 9, 0);
            boolean claimed = claim(c, p, 1, 1);
            c.give(p, SOY_SEED, 3);
            hold(c, p, Ctx.item(SOY_SEED, 3));
            primeGrade(c, p, crop(1, 0, 0), "soybean");
            plant(c, p, crop(1, 0, 0), "soybean");
            c.await(() -> records(c, "P1") == 1, T);
            c.ticks(5);
            plant(c, p, crop(1, 1, 1), "soybean");
            c.await(() -> records(c, "P1") == 2, T);
            // 기록 없는 작물 (심기 기록이 없어진 경우): 회수가 실제 작물까지 지워야 한다.
            c.run(() -> BukkitCustomCropsPlugin.getInstance().getAPI().placeCrop(crop(1, 4, 0), "soybean", 0));
            c.ticks(10);
            var admin = c.join("s8fm_admin" + Integer.toHexString(ThreadLocalRandom.current().nextInt(0x1000, 0x10000)),
                    "shktown.farming.admin");
            var info = c.command(admin, "농지관리 정보 P1", "재배 기록", T);
            var lines = c.command(admin, "농지관리 회수 P1 S8 회수 검증", "회수했", T);
            c.ticks(20);
            boolean cropsGone = point(c, crop(1, 0, 0)) == -1 && point(c, crop(1, 1, 1)) == -1 && point(c, crop(1, 4, 0)) == -1;
            hold(c, p, Ctx.item(SOY_SEED, 1));
            boolean replant = plant(c, p, crop(1, 2, 1), "soybean");
            c.setBalance(p, 10_000);
            var rebuy = c.commandAny(p, "농지 서류구매 1", T, "샀습니다", "이미");
            c.check("FARM-I1-revoke", "FARMING-DEC-013", claimed && owned(c, "P1") == 0 && records(c, "P1") == 0 && cropsGone
                            && !replant && Ctx.has(rebuy, "샀습니다"),
                    "정보=" + info + " 회수=" + lines + " 소유=" + owned(c, "P1") + " 기록=" + records(c, "P1") + " 작물 제거="
                            + cropsGone + " 회수 후 심기=" + replant + " 재구매=" + rebuy);
        });

        // 5×5 밭의 가운데 물 (개발자 2026-12-22): 등록하면 가운데만 물, 나머지 24칸은 화분. 아래가 비어도 새지 않고 심을 수 없다.
        c.scenario("FARM-L1-center-water", "FARMING-REQ-002·003 (가운데 물)", () -> {
            var p = farmer(c, "s8fm_water", 9, 0);
            c.run(() -> world().getBlockAt(plotX(6) + 2, Y - 1, plotZ(6) + 2).setType(Material.AIR));
            boolean claimed = claim(c, p, 1, 6);
            c.ticks(60);
            int pots = c.main(() -> potCount(6));
            boolean water = c.main(() -> centerIsWater(6));
            boolean dry = c.main(() -> world().getBlockAt(plotX(6) + 2, Y - 1, plotZ(6) + 2).getType() == Material.AIR);
            hold(c, p, Ctx.item(SOY_SEED, 2));
            boolean center = plant(c, p, crop(6, 2, 2), "soybean");
            boolean beside = plant(c, p, crop(6, 2, 1), "soybean");
            c.await(() -> records(c, "P6") == 1, T);
            boolean oneRecord = records(c, "P6") == 1;
            // 심기 이벤트를 직접 만들지 않고 화분을 씨앗으로 우클릭한 CraftEngine 이벤트부터 태운다. CustomCrops가 화분·씨앗·화분 허용
            // 목록을 스스로 판정한다. 봇은 CraftEngine 접속자로 등록되지 않아 PlayerInteractEvent는 CraftEngine이 무시한다.
            boolean ceUser = c.main(() -> BukkitAdaptor.adapt(p.player()) != null);
            c.run(() -> {
                var pot = world().getBlockAt(plotX(6), Y, plotZ(6));
                p.player().teleport(pot.getLocation().add(0.5, 1, 1.5));
                Bukkit.getPluginManager().callEvent(new CustomBlockInteractEvent(p.player(), pot.getLocation(),
                        pot.getLocation().add(0.5, 1, 0.5), CraftEngineBlocks.getCustomBlockState(pot), pot, BlockFace.UP,
                        InteractionHand.MAIN_HAND, CustomBlockInteractEvent.Action.RIGHT_CLICK,
                        p.player().getInventory().getItemInMainHand()));
            });
            boolean clicked = c.await(() -> point(c, crop(6, 0, 0)) == 0 && records(c, "P6") == 2, T);
            int seeds = c.main(() -> p.player().getInventory().getItemInMainHand().getAmount());
            c.check("FARM-L3-seed-click", "FARMING-REQ-003 (화분에 심기)", clicked && seeds == 0,
                    "우클릭으로 심기=" + clicked + " 점수=" + point(c, crop(6, 0, 0)) + " 기록=" + records(c, "P6")
                            + " 남은 씨앗=" + seeds + " (봇의 CraftEngine 등록=" + ceUser + ")");
            c.check("FARM-L1-center-water", "가운데 물", claimed && water && pots == 24 && dry && !center && beside && oneRecord,
                    "등록=" + claimed + " 가운데 물=" + water + " 화분=" + pots + " 아래 칸 비어 있음=" + dry + " 가운데 심기="
                            + center + " 옆 칸 심기=" + beside + " 기록=" + records(c, "P6"));
        });

        // 물 보호: 남도 주인도 양동이로 퍼 가거나 붓지 못하고, 주인이 물 칸을 블록으로 덮지 못한다. 옆 화분 위는 주인이 놓을 수 있다.
        c.scenario("FARM-L2-water-protected", "FARMING-REQ-007 (가운데 물)", () -> {
            var p = farmer(c, "s8fm_bucket", 9, 0);
            boolean claimed = claim(c, p, 1, 7);
            c.ticks(60);
            var stranger = farmer(c, "s8fm_thief", 9, 0);
            var result = c.main(() -> {
                var water = world().getBlockAt(plotX(7) + 2, Y, plotZ(7) + 2);
                var beside = world().getBlockAt(plotX(7) + 1, Y + 1, plotZ(7) + 1);
                return java.util.List.of(bucketFill(stranger.player(), water), bucketFill(p.player(), water),
                        bucketEmpty(stranger.player(), beside), bucketEmpty(p.player(), beside),
                        place(p.player(), water), !place(p.player(), beside));
            });
            boolean water = c.main(() -> centerIsWater(7));
            c.check("FARM-L2-water-protected", "가운데 물", claimed && water && !result.contains(false),
                    "등록=" + claimed + " 물 유지=" + water + " [남 퍼 가기, 주인 퍼 가기, 남 붓기, 주인 붓기, 주인 물 칸 설치] 취소와"
                            + " 주인 다른 칸 설치 허용=" + result);
        });

        // 맵 보호 (개발자 2026-12-23): 돌·판자·CraftEngine 건축 블록이 섞인 밭은 등록을 거절하고 25칸과 서류를 그대로 둔다.
        c.scenario("FARM-M1-blocked-claim", "FARMING-REQ-002 (맵 덮어쓰기 금지)", () -> {
            var p = farmer(c, "s8fm_ground", 9, 0);
            c.run(() -> {
                ground(12, 0, 0).setType(Material.STONE);
                ground(12, 1, 0).setType(Material.OAK_PLANKS);
                ground(12, 2, 0).setType(Material.COARSE_DIRT); // DIRT는 옆 잔디가 번져 바뀐다
                ground(12, 3, 0).setType(Material.GRASS_BLOCK);
                CraftEngineBlocks.place(ground(12, 4, 4).getLocation(), BUILDING, false);
                ground(12, 2, 2).setType(Material.STONE_BRICKS);
            });
            var before = c.main(() -> groundIds(12));
            c.setBalance(p, 10_000);
            c.command(p, "농지 서류구매 1", "샀습니다", T);
            hold(c, p, c.main(() -> firstDeed(p.player())));
            useDeed(c, p, crop(12, 3, 3));
            c.ticks(60);
            var after = c.main(() -> groundIds(12));
            int deeds = c.count(p, DEED_1);
            long ownedBefore = owned(c, "P12");
            var where = plotX(12) + "," + Y + "," + plotZ(12) + "(STONE)";
            boolean logged = c.serverLog().contains("농지 P12 등록을 거절했습니다") && c.serverLog().contains(where);
            c.check("FARM-M1-blocked-claim", "맵 덮어쓰기 금지", before.contains(BUILDING.toString()) && before.equals(after)
                            && deeds == 1 && ownedBefore == 0 && logged,
                    "25칸 그대로=" + before.equals(after) + " 서류=" + deeds + " 소유=" + ownedBefore + " 콘솔 좌표=" + logged
                            + " 바닥=" + after);
            // 막던 블록을 흙으로 고치면 같은 서류로 등록되고, 이미 있던 화분과 물은 그대로 쓴다.
            c.run(() -> {
                ground(12, 0, 0).setType(Material.DIRT);
                ground(12, 1, 0).setType(Material.COARSE_DIRT);
                CraftEngineBlocks.remove(ground(12, 4, 4));
                CraftEngineBlocks.place(ground(12, 4, 4).getLocation(), WET_POT, false);
                ground(12, 2, 2).setType(Material.WATER);
            });
            useDeed(c, p, crop(12, 3, 3));
            boolean claimed = c.await(() -> owned(c, "P12") == 1 && c.count(p, DEED_1) == 0, T);
            c.ticks(20);
            int pots = c.main(() -> potCount(12));
            c.check("FARM-M2-claim-after-fix", "FARMING-REQ-002", claimed && pots == 24 && c.main(() -> centerIsWater(12)),
                    "등록=" + claimed + " 화분=" + pots + " 가운데 물=" + c.main(() -> centerIsWater(12)));
        });

        // 회수는 우리 작물만 지운다: 작물 자리에 놓인 횃불과 CraftEngine 건축 블록은 작물 데이터가 남아 있어도 남긴다.
        c.scenario("FARM-M3-revoke-keeps-decor", "FARMING-DEC-013 (맵 덮어쓰기 금지)", () -> {
            var p = farmer(c, "s8fm_decor", 9, 0);
            boolean claimed = claim(c, p, 1, 14);
            c.ticks(20);
            c.run(() -> {
                var api = BukkitCustomCropsPlugin.getInstance().getAPI();
                api.placeCrop(crop(14, 0, 0), "soybean", 0);
                api.placeCrop(crop(14, 2, 0), "soybean", 0);
                api.placeCrop(crop(14, 4, 0), "soybean", 0);
                crop(14, 2, 0).getBlock().setType(Material.TORCH, false);
                CraftEngineBlocks.place(crop(14, 4, 0), BUILDING, false);
                crop(14, 0, 4).getBlock().setType(Material.TORCH, false);
            });
            boolean planted = point(c, crop(14, 0, 0)) == 0 && point(c, crop(14, 2, 0)) == 0 && point(c, crop(14, 4, 0)) == 0;
            var admin = c.join("s8fm_admin" + Integer.toHexString(ThreadLocalRandom.current().nextInt(0x1000, 0x10000)),
                    "shktown.farming.admin");
            c.command(admin, "농지관리 회수 P14 S8 장식 유지 검증", "회수했", T);
            c.ticks(20);
            var left = c.main(() -> java.util.List.of(blockId(crop(14, 0, 0).getBlock()), blockId(crop(14, 2, 0).getBlock()),
                    blockId(crop(14, 4, 0).getBlock()), blockId(crop(14, 0, 4).getBlock())));
            boolean data = point(c, crop(14, 0, 0)) == -1 && point(c, crop(14, 2, 0)) == -1 && point(c, crop(14, 4, 0)) == -1;
            c.check("FARM-M3-revoke-keeps-decor", "맵 덮어쓰기 금지", claimed && planted && data
                            && left.equals(java.util.List.of("AIR", "TORCH", BUILDING.toString(), "TORCH")),
                    "작물 데이터 있었음=" + planted + " 지워짐=" + data + " 남은 블록=" + left);
        });

        // 지어진 밭 일괄 등록: 공중에 온전한 밭 둘과 모서리가 나무인 밭 하나를 짓고 /shkmap plots로 찾는다.
        c.scenario("FARM-P1-plots-import", "farming.md (지어진 밭 일괄 등록)", () -> {
            var admin = c.join("s8fp_admin" + Integer.toHexString(ThreadLocalRandom.current().nextInt(0x1000, 0x10000)),
                    "shktown.mapsetup", "shktown.admin");
            var file = Bukkit.getPluginManager().getPlugin("SHKTown").getDataFolder().toPath().resolve("farming.yml");
            var before = Files.readString(file, StandardCharsets.UTF_8);
            c.run(() -> {
                builtField(1080, 1020, WET_POT);
                builtField(1086, 1020, Key.of("customcrops:dry_pot"));
                builtField(1092, 1020, WET_POT);
                CraftEngineBlocks.remove(world().getBlockAt(1092, BUILT_Y, 1020));
                world().getBlockAt(1092, BUILT_Y, 1020).setType(Material.OAK_LOG);
            });
            var map = c.main(FarmingPhases::builtIds);
            var preview = c.commandAny(admin, "shkmap plots", 60_000, "새 밭을 등록하려면", "밭을 찾지 못했습니다");
            var untouched = Files.readString(file, StandardCharsets.UTF_8).equals(before);
            boolean near = c.serverLog().contains("- 1092, " + BUILT_Y + ", 1020의 밭: 1칸 1092," + BUILT_Y + ",1020(OAK_LOG)");
            c.check("FARM-P1-preview", "farming.md", Ctx.has(preview, "새로 찾은 밭 2개, 이미 등록된 밭 16개") && near && untouched,
                    "안내=" + preview + " 빠진 밭 좌표=" + near + " 파일 그대로=" + untouched);

            c.commandAny(admin, "shkmap plots 등록 " + Ctx.ADMIN_REASON, 30_000, "개를 farming.yml에 저장", "저장하지 않았습니다");
            c.ticks(60);
            var after = Files.readString(file, StandardCharsets.UTF_8);
            var added = after.lines().filter(line -> !before.contains(line)).toList();
            var kept = before.lines().allMatch(after.lines().toList()::contains);
            boolean same = map.equals(c.main(FarmingPhases::builtIds));
            c.check("FARM-P2-import", "farming.md, 맵 덮어쓰기 금지", added.size() == 2 && added.getFirst().contains("F1")
                            && added.getLast().contains("F2") && kept && same,
                    "더한 줄=" + added + " 나머지 줄 유지=" + kept + " 맵 그대로=" + same);

            var again = c.commandAny(admin, "shkmap plots", 60_000, "새로 찾은 밭", "밭을 찾지 못했습니다");
            c.ticks(20);
            c.check("FARM-P3-applied", "farming.md", Ctx.has(again, "새로 찾은 밭 0개, 이미 등록된 밭 18개"), "다시 찾기=" + again);

            var p = farmer(c, "s8fp_buy", 9, 0);
            c.setBalance(p, 10_000);
            c.command(p, "농지 서류구매 1", "샀습니다", T);
            hold(c, p, c.main(() -> firstDeed(p.player())));
            useDeed(c, p, new Location(world(), 1080.5, BUILT_Y + 1, 1020.5));
            c.check("FARM-P4-claim-imported", "FARMING-REQ-002", c.await(() -> owned(c, "F1") == 1, T), "F1 소유=" + owned(c, "F1"));

            // 구역을 옮겨 밖에 남은 밭: 농사는 farming.yml을 거절하지만 /shkmap plots로 정리할 수 있다. 주인이 있으면 빼지 않는다.
            c.run(() -> builtField(1080, 1026, WET_POT));
            var good = Files.readString(file, StandardCharsets.UTF_8);
            Files.writeString(file, good.replaceFirst("(?m)^plots:.*$",
                    "$0\n  - {id: OUT1, x: 10, y: -61, z: 10}\n  - {id: OUT2, x: 20, y: -61, z: 10}"), StandardCharsets.UTF_8);
            try (var core = c.core()) {
                for (var plot : java.util.List.of("OUT2", "F3")) { // F3: 목록에는 없고 주인 기록만 남은 ID
                    Ctx.update(core, "INSERT INTO farm_plot_owners (plot_id, player_uuid, slot, acquired_at) VALUES (?, ?, 1, 0)",
                            plot, java.util.UUID.randomUUID().toString());
                }
            }
            var rejected = c.commandAny(admin, "shktown reload farming " + Ctx.ADMIN_REASON, 30_000, "[실패]", "[적용]");
            var ownedOutside = c.commandAny(admin, "shkmap plots", 60_000, "주인이 있는 밭이 구역 밖에", "밭을 등록하려면", "밭을 찾지 못했습니다");
            var refused = c.commandAny(admin, "shkmap plots 등록 " + Ctx.ADMIN_REASON, 30_000, "먼저 /shkmap plots", "개를 farming.yml에 저장");
            boolean stays = Files.readString(file, StandardCharsets.UTF_8).contains("OUT2");
            c.check("FARM-P5-owned-outside-kept", "FARMING-DEC-013", Ctx.has(rejected, "OUT1") && stays
                            && Ctx.has(ownedOutside, "빼지 않는 밭 1개: OUT2") && Ctx.has(refused, "먼저 /shkmap plots"),
                    "다시 읽기=" + rejected + " 찾기=" + ownedOutside + " 등록=" + refused + " 목록에 남음=" + stays);

            try (var core = c.core()) {
                Ctx.update(core, "DELETE FROM farm_plot_owners WHERE plot_id = ?", "OUT2");
            }
            var freeOutside = c.commandAny(admin, "shkmap plots", 60_000, "새 밭을 등록하려면", "주인이 있는 밭이", "밭을 찾지 못했습니다");
            c.commandAny(admin, "shkmap plots 등록 " + Ctx.ADMIN_REASON, 30_000, "개는 뺐습니다", "저장하지 않았습니다");
            c.ticks(60);
            var cleaned = Files.readString(file, StandardCharsets.UTF_8);
            var extra = cleaned.lines().filter(line -> !good.contains(line)).toList();
            var last = c.commandAny(admin, "shkmap plots", 60_000, "새로 찾은 밭", "밭을 찾지 못했습니다");
            var reload = c.commandAny(admin, "shktown reload farming " + Ctx.ADMIN_REASON, 30_000, "[실패]", "[적용]");
            c.check("FARM-P6-unowned-outside-dropped", "farming.md", Ctx.has(freeOutside, "목록에서 빼는 밭 2개: OUT1") && !cleaned.contains("OUT")
                            && good.lines().allMatch(cleaned.lines().toList()::contains) && extra.size() == 1 && extra.getFirst().contains("F4")
                            && Ctx.has(last, "새로 찾은 밭 0개, 이미 등록된 밭 19개") && !Ctx.has(reload, "[실패]"),
                    "찾기=" + freeOutside + " 더한 줄=" + extra + " 다시 찾기=" + last + " 다시 읽기=" + reload);
        });

        // 재시작 준비: 주인 있는 밭 바닥을 다른 블록으로 바꿔 둔다. 켤 때 되돌리거나 화분을 깔면 안 된다 (FARM-M4).
        c.scenario("MB-farming-license", "프리알파 재검증 42, POL-052", () -> MenuButtonPhases.farmingLicense(c));

        c.scenario("FARM-M0-restart-prep", "FARMING-REQ-002 (맵 덮어쓰기 금지)", () -> {
            var p = farmer(c, "s8fm_keep", 9, 0);
            boolean claimed = claim(c, p, 1, 13);
            c.ticks(20);
            var ids = c.main(() -> {
                for (int dx = 0; dx < 5; dx++) {
                    CraftEngineBlocks.remove(ground(13, dx, 0));
                }
                ground(13, 0, 0).setType(Material.STONE);
                ground(13, 1, 0).setType(Material.OAK_PLANKS);
                ground(13, 2, 0).setType(Material.DIRT);
                ground(13, 3, 0).setType(Material.GRASS_BLOCK);
                CraftEngineBlocks.place(ground(13, 4, 0).getLocation(), BUILDING, false);
                ground(13, 2, 2).setType(Material.STONE_BRICKS);
                return groundIds(13);
            });
            Files.writeString(c.plugin.getDataFolder().toPath().resolve(GROUND_FILE), ids, StandardCharsets.UTF_8);
            c.check("FARM-M0-restart-prep", "맵 덮어쓰기 금지", claimed && ids.contains(BUILDING.toString()), "바닥=" + ids);
        });

        // 재시작 준비: 8급 플레이어가 P5에 토마토(30분)를 심고, 재시작 전 SQL이 심은 시각을 2시간 앞당긴다.
        c.scenario("FARM-J0-restart-prep", "FARMING-REQ-003 (오프라인 성장)", () -> {
            var p = farmer(c, "s8fa_rs", 8, 0);
            boolean claimed = claim(c, p, 1, 5);
            hold(c, p, Ctx.item(TOMATO_SEED, 2));
            primeGrade(c, p, crop(5, 0, 0), "shk_tomato");
            boolean ok = plant(c, p, crop(5, 0, 0), "shk_tomato");
            c.await(() -> records(c, "P5") == 1, T);
            Files.writeString(c.plugin.getDataFolder().toPath().resolve(RESTART_FILE), p.name, StandardCharsets.UTF_8);
            Files.writeString(c.plugin.getDataFolder().toPath().resolve("prestart.sql"),
                    "UPDATE farm_crops SET planted_at = planted_at - 7200000 WHERE plot_id = 'P5';\n"
                            // 가운데가 화분이던 때 심은 작물이 남은 밭을 흉내 낸다 (FARM-J4)
                            + "INSERT INTO farm_crops (world, x, y, z, plot_id, player_uuid, crop_id, planted_at) SELECT world, x + 2,"
                            + " y, z + 2, plot_id, player_uuid, crop_id, planted_at FROM farm_crops WHERE plot_id = 'P5';\n",
                    StandardCharsets.UTF_8);
            c.run(() -> {
                var center = crop(5, 2, 2);
                net.momirealms.craftengine.bukkit.api.CraftEngineBlocks.place(center.clone().subtract(0, 1, 0),
                        WET_POT, false);
                BukkitCustomCropsPlugin.getInstance().getAPI().placeCrop(center, "shk_tomato", 0);
            });
            c.ticks(5);
            c.check("FARM-J0-restart-prep", "FARMING-REQ-003", claimed && ok && records(c, "P5") == 1
                    && point(c, crop(5, 0, 0)) == 0, "밭=" + claimed + " 토마토=" + ok + " 점수=" + point(c, crop(5, 0, 0)));
        });

        // 마지막: 드레인 중 심기 거부 (안전 종료로 서버가 꺼진다)
        hold(c, owner, Ctx.item(SOY_SEED, 1));
        boolean drained = c.main(() -> {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "shkstop S8 농사 드레인 검증");
            var config = Registries.CROP.get("soybean");
            var event = new CropPlantEvent(owner.player(), owner.player().getInventory().getItemInMainHand(), EquipmentSlot.HAND,
                    crop(0, 3, 3), config, BuiltInBlockMechanics.CROP.createBlockState(), 0);
            Bukkit.getPluginManager().callEvent(event);
            return event.isCancelled();
        });
        c.check("FARM-K1-drain", "3.1, OPERATIONS", drained, "드레인 중 심기 취소=" + drained);
        c.write(c.plugin.getDataFolder().toPath().resolve("results").resolve(c.phase + ".json"));
        return "drain";
    }

    private static boolean bucketFill(org.bukkit.entity.Player player, org.bukkit.block.Block block) {
        var event = new org.bukkit.event.player.PlayerBucketFillEvent(player, block, block, org.bukkit.block.BlockFace.UP,
                Material.BUCKET, new org.bukkit.inventory.ItemStack(Material.WATER_BUCKET), EquipmentSlot.HAND);
        Bukkit.getPluginManager().callEvent(event);
        return event.isCancelled();
    }

    private static boolean bucketEmpty(org.bukkit.entity.Player player, org.bukkit.block.Block block) {
        var event = new org.bukkit.event.player.PlayerBucketEmptyEvent(player, block, block, org.bukkit.block.BlockFace.UP,
                Material.LAVA_BUCKET, new org.bukkit.inventory.ItemStack(Material.BUCKET), EquipmentSlot.HAND);
        Bukkit.getPluginManager().callEvent(event);
        return event.isCancelled();
    }

    private static boolean place(org.bukkit.entity.Player player, org.bukkit.block.Block block) {
        var event = new org.bukkit.event.block.BlockPlaceEvent(block, block.getState(),
                block.getRelative(org.bukkit.block.BlockFace.DOWN), new org.bukkit.inventory.ItemStack(Material.STONE), player,
                true, EquipmentSlot.HAND);
        Bukkit.getPluginManager().callEvent(event);
        return event.isCancelled();
    }

    /** 밭 찾기 시험용 밭의 높이. 농사 구역 안의 공중이라 땅의 흙과 이어지지 않는다. */
    private static final int BUILT_Y = -56;

    private static void builtField(int x, int z, Key pot) {
        for (int dx = 0; dx < 5; dx++) {
            for (int dz = 0; dz < 5; dz++) {
                var block = world().getBlockAt(x + dx, BUILT_Y, z + dz);
                if (dx == 2 && dz == 2) {
                    world().getBlockAt(x + dx, BUILT_Y - 1, z + dz).setType(Material.STONE);
                    block.setType(Material.WATER, false);
                } else {
                    CraftEngineBlocks.place(block.getLocation(), pot, false);
                }
            }
        }
    }

    private static String builtIds() {
        var ids = new StringBuilder();
        for (int x = 1079; x <= 1097; x++) {
            for (int z = 1019; z <= 1025; z++) {
                ids.append(blockId(world().getBlockAt(x, BUILT_Y, z))).append(' ');
            }
        }
        return ids.toString();
    }

    private static org.bukkit.block.Block ground(int plot, int dx, int dz) {
        return world().getBlockAt(plotX(plot) + dx, Y, plotZ(plot) + dz);
    }

    private static String blockId(org.bukkit.block.Block block) {
        return CraftEngineBlocks.isCustomBlock(block)
                ? BukkitCustomCropsPlugin.getInstance().getItemManager().blockID(block) : block.getType().name();
    }

    /** 밭 바닥 25칸의 블록 종류 (비교용). */
    private static String groundIds(int plot) {
        var ids = new java.util.ArrayList<String>();
        for (int dx = 0; dx < 5; dx++) {
            for (int dz = 0; dz < 5; dz++) {
                ids.add(blockId(ground(plot, dx, dz)));
            }
        }
        return String.join(" ", ids);
    }

    private static boolean centerIsWater(int plot) {
        return world().getBlockAt(plotX(plot) + 2, Y, plotZ(plot) + 2).getType() == Material.WATER;
    }

    /** 밭의 화분(CraftEngine 블록) 칸 수. */
    private static int potCount(int plot) {
        int count = 0;
        for (int dx = 0; dx < 5; dx++) {
            for (int dz = 0; dz < 5; dz++) {
                if (net.momirealms.craftengine.bukkit.api.CraftEngineBlocks.isCustomBlock(
                        world().getBlockAt(plotX(plot) + dx, Y, plotZ(plot) + dz))) {
                    count++;
                }
            }
        }
        return count;
    }

    private static String sell(Player player, String product) {
        var shop = ConfigManager.configManager.getShop("shk_farming");
        if (shop == null) {
            throw new IllegalStateException("샌드박스 상점 shk_farming이 없음");
        }
        return SellProductMethod.startSell(shop.getProduct(product), player, true, false, 1).getStatus().name();
    }

    // ---------- after-farming ----------

    static String after(Ctx c) throws Exception {
        c.await(() -> c.serverLog().contains("농사를 켰") || c.serverLog().contains("농사를 켜지 못했"), 90_000);
        c.ticks(20); // 기동 때 화분·물 배치가 끝난 뒤 (prepareLand가 밭 블록을 경작지로 덮으므로 먼저 본다)
        boolean waterKept = c.main(() -> centerIsWater(6)) && c.main(() -> potCount(6)) == 24;
        boolean centerPotKept = c.main(() -> !centerIsWater(5)) && point(c, crop(5, 2, 2)) >= 0;
        var groundAfter = c.main(() -> groundIds(13));
        prepareLand(c);
        c.scenario("FARM-M4-restart-keeps-ground", "FARMING-REQ-002 (맵 덮어쓰기 금지)", () -> {
            var before = Files.readString(c.plugin.getDataFolder().toPath().resolve(GROUND_FILE), StandardCharsets.UTF_8);
            var where = plotX(13) + "," + Y + "," + plotZ(13) + "(STONE)";
            boolean logged = c.serverLog().contains("주인이 있는 농지 P13") && c.serverLog().contains(where);
            c.check("FARM-M4-restart-keeps-ground", "맵 덮어쓰기 금지", before.equals(groundAfter) && owned(c, "P13") == 1 && logged,
                    "25칸 그대로=" + before.equals(groundAfter) + " 소유=" + owned(c, "P13") + " 콘솔 좌표=" + logged + " 바닥=" + groundAfter);
        });
        var name = Files.readString(c.plugin.getDataFolder().toPath().resolve(RESTART_FILE), StandardCharsets.UTF_8).trim();
        var p = c.join(name);
        c.scenario("FARM-J1-restart", "FARMING-REQ-003, DEC-001", () -> {
            boolean kept = owned(c, "P5") == 1 && records(c, "P5") == 2;
            boolean visual = c.await(() -> point(c, crop(5, 0, 0)) == 3, 30_000);
            hold(c, p, Ctx.item(SICKLE, 1));
            harvest(c, p, crop(5, 0, 0));
            c.await(() -> xp(c, p) == 7, T);
            c.ticks(10);
            c.check("FARM-J1-kept", "FARMING-REQ-002·003", kept, "재시작 후 소유·재배 기록 유지");
            c.check("FARM-J2-offline-growth", "FARMING-REQ-003 (정지 중 경과)", visual, "외형이 다 자란 단계로 따라감");
            c.check("FARM-J3-harvest-after-restart", "FARMING-REQ-005", xp(c, p) == 7
                            && c.count(p, "shktown:farming_tomato") >= 1 && records(c, "P5") == 1,
                    "XP=" + xp(c, p) + " 토마토=" + c.count(p, "shktown:farming_tomato") + " 기록=" + records(c, "P5"));
        });
        c.scenario("FARM-J4-center-crop", "FARMING-REQ-003 (가운데 물)", () -> {
            boolean ripe = c.await(() -> point(c, crop(5, 2, 2)) == 3, 30_000);
            harvest(c, p, crop(5, 2, 2));
            c.await(() -> records(c, "P5") == 0, T);
            c.ticks(5);
            boolean water = c.main(() -> centerIsWater(5));
            c.check("FARM-J4-center-crop", "가운데 물, 맵 덮어쓰기 금지", waterKept && centerPotKept && ripe && !water && xp(c, p) == 14
                            && records(c, "P5") == 0,
                    "재시작 뒤 P6 물·화분 유지=" + waterKept + " P5 가운데 작물 유지=" + centerPotKept + " 다 자람=" + ripe
                            + " 수확 뒤 물로 바뀜=" + water + " XP=" + xp(c, p) + " 기록=" + records(c, "P5"));
        });
        return "stop";
    }

    // ---------- farming-bad ----------

    static String bad(Ctx c) throws Exception {
        c.await(() -> c.serverLog().contains("농사를 켰") || c.serverLog().contains("농사를 켜지 못했"), 60_000);
        var p = c.join("s8_farm_bad");
        c.console("shktown-tutorial-complete " + p.id);
        c.await(() -> c.coreScalar("SELECT COUNT(*) FROM player_licenses WHERE player_uuid = ?", p.id.toString()) >= 3, T);
        hold(c, p, Ctx.registered(SOY_SEED) ? Ctx.item(SOY_SEED, 1) : new ItemStack(Material.WHEAT_SEEDS));
        boolean cancelled = c.main(() -> {
            var event = new CropPlantEvent(p.player(), p.player().getInventory().getItemInMainHand(), EquipmentSlot.HAND,
                    crop(6, 0, 0), Registries.CROP.get("soybean"), BuiltInBlockMechanics.CROP.createBlockState(), 0);
            Bukkit.getPluginManager().callEvent(event);
            return event.isCancelled();
        });
        var wood = c.commandAny(p, "벌목", T, "급 ·", "라이센스", "활성화되어 있지 않", "처리하지 못했");
        var farming = c.commandAny(p, "농사", 5_000, "급 ·", "활성화되어 있지 않", "처리하지 못했");
        var log = c.serverLog();
        c.check("FARM-BAD-guard", "FARMING-REQ-012", cancelled, "모듈 실패 시 CC 심기 차단: 취소=" + cancelled);
        c.check("FARM-BAD-isolation", "FARMING-REQ-012, S9 M2", Ctx.has(wood, "급 ·") && !Ctx.has(farming, "급 ·")
                        && log.contains("농사를 켜지 못했"),
                "벌목=" + wood + " 농사=" + farming);
        return "stop";
    }
}
