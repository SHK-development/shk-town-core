package kr.shkworld.shktown.runtimetests;

import cn.superiormc.ultimateshop.managers.ConfigManager;
import cn.superiormc.ultimateshop.methods.Product.SellProductMethod;
import io.papermc.paper.datacomponent.DataComponentTypes;
import net.momirealms.customfishing.api.event.FishingEffectApplyEvent;
import net.momirealms.customfishing.api.event.FishingResultEvent;
import net.momirealms.customfishing.api.event.RodCastEvent;
import net.momirealms.customfishing.api.mechanic.context.Context;
import net.momirealms.customfishing.api.mechanic.effect.Effect;
import net.momirealms.customfishing.api.mechanic.fishing.CustomFishingHook;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.FishHook;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.util.List;

import static kr.shkworld.shktown.runtimetests.Phases.T;

/**
 * S10 낚시 (docs/specs/living/fishing.md). 가짜 플레이어는 실제로 낚싯대를 던질 수 없으므로, CustomFishing 2.3.28의
 * 실제 이벤트 클래스({@link RodCastEvent} → {@link FishingEffectApplyEvent} FISHING → {@link FishingResultEvent})를 CF와
 * 같은 순서로 발생시켜 Core 흐름을 검증한다. CF 내부 판단(대기시간 계산, 미니게임, 이벤트 순서)은 검증하지 않는다 (수동 점검).
 *
 * <ul>
 *   <li>{@code fishing}: 정상 설정. 기동, 낚싯대 구매, 시작 허용·거부, 대기 보정, 보상·경험치, 중복 결과, 실패, 낚시찌 모드,
 *       승급, 납품, 상점 매칭, 섭취 차단, 드레인 중 거부(마지막, 안전 종료로 끝남).</li>
 *   <li>{@code fishing-bad}: 깨진 {@code fishing.yml}(실행기가 씀). 낚시만 꺼지고 CF 보상은 차단, 벌목은 동작.</li>
 * </ul>
 */
final class FishingPhases {
    private FishingPhases() {}

    static final String REFS = "S10 fishing.md";
    static final String ROD = "shktown:fishing_rod_basic";
    static final String PERCH = "shktown:fishing_perch";
    static final String CARP = "shktown:fishing_carp";
    static final String SALMON = "shktown:fishing_salmon";
    static final String FLOAT = "shktown:fishing_float";
    static final List<String> REWARD_IDS = List.of(PERCH, CARP, SALMON, "shktown:fishing_clam", "shktown:fishing_shrimp",
            "shktown:fishing_aquamarine", "shktown:fishing_pearl", "shktown:fishing_ambergris");

    static String run(Ctx c) throws Exception {
        return switch (c.phase) {
            case "fishing" -> fishing(c);
            case "fishing-bad" -> bad(c);
            default -> throw new IllegalArgumentException("알 수 없는 단계: " + c.phase);
        };
    }

    // ---------- 이벤트 모사 ----------

    /** 낚시 한 번의 시작. 반환: [CF 이벤트 취소, 바닐라 이벤트 취소]. 찌 엔티티는 실제로 띄운다. */
    record Cast(boolean cancelled, boolean vanillaCancelled, FishHook hook) {}

    static Cast cast(Ctx c, Bot bot) {
        return c.main(() -> {
            Player player = bot.player();
            FishHook hook = player.launchProjectile(FishHook.class);
            var fish = new PlayerFishEvent(player, null, hook, EquipmentSlot.HAND, PlayerFishEvent.State.FISHING);
            var event = new RodCastEvent(fish, null);
            Bukkit.getPluginManager().callEvent(event);
            return new Cast(event.isCancelled(), fish.isCancelled(), hook);
        });
    }

    /** 대기 시작 (CF가 찌가 물에 들어간 뒤 보내는 FISHING 단계). 반환: 이벤트 뒤 waitTimeAdder. */
    static double waitStart(Ctx c, Bot bot, FishHook hook) {
        return c.main(() -> {
            var effect = Effect.newInstance();
            Bukkit.getPluginManager().callEvent(
                    new FishingEffectApplyEvent(fakeHook(bot.player(), hook), effect, FishingEffectApplyEvent.Stage.FISHING));
            return effect.waitTimeAdder();
        });
    }

    /** 결과. 반환: 취소 여부. */
    static boolean result(Ctx c, Bot bot, FishHook hook, boolean success) {
        return c.main(() -> {
            var event = new FishingResultEvent(Context.player(bot.player()),
                    success ? FishingResultEvent.Result.SUCCESS : FishingResultEvent.Result.FAILURE, hook, null);
            Bukkit.getPluginManager().callEvent(event);
            return event.isCancelled();
        });
    }

    /** CF 훅 객체는 생성자가 CF 내부 작업을 시작하므로, 이벤트가 읽는 두 필드(context, hook)만 채운 인스턴스를 쓴다 (프로브 전용). */
    private static CustomFishingHook fakeHook(Player player, FishHook hook) throws Exception {
        var unsafeField = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        var unsafe = (sun.misc.Unsafe) unsafeField.get(null);
        var instance = (CustomFishingHook) unsafe.allocateInstance(CustomFishingHook.class);
        var context = CustomFishingHook.class.getDeclaredField("context");
        context.setAccessible(true);
        context.set(instance, Context.player(player));
        var entity = CustomFishingHook.class.getDeclaredField("hook");
        entity.setAccessible(true);
        entity.set(instance, hook);
        return instance;
    }

    static void hold(Ctx c, Bot bot, ItemStack item) {
        c.run(() -> {
            bot.player().setGameMode(GameMode.SURVIVAL);
            bot.player().getInventory().setHeldItemSlot(0);
            bot.player().getInventory().setItem(0, item);
        });
    }

    /** 인벤토리에서 빈 커서로 핫바 0번(raw 36)을 우클릭. 반환: 취소 여부. */
    static boolean rightClickRod(Ctx c, Bot bot) {
        return c.main(() -> {
            var view = bot.player().getOpenInventory();
            view.setCursor(null);
            var event = new InventoryClickEvent(view, InventoryType.SlotType.QUICKBAR, 36, ClickType.RIGHT,
                    InventoryAction.PICKUP_HALF);
            Bukkit.getPluginManager().callEvent(event);
            return event.isCancelled();
        });
    }

    static boolean floatMode(Ctx c, Bot bot) {
        return c.main(() -> {
            var rod = bot.player().getInventory().getItem(0);
            if (rod == null || !rod.hasItemMeta()) {
                return false;
            }
            Byte value = rod.getItemMeta().getPersistentDataContainer()
                    .get(new NamespacedKey("shktown", "fishing_float"), PersistentDataType.BYTE);
            return value != null && value == 1;
        });
    }

    static String lore(Ctx c, Bot bot) {
        return c.main(() -> {
            var rod = bot.player().getInventory().getItem(0);
            var lines = rod == null || !rod.hasItemMeta() || rod.getItemMeta().lore() == null ? List.<net.kyori.adventure.text.Component>of()
                    : rod.getItemMeta().lore();
            return String.join("|", lines.stream()
                    .map(line -> net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(line))
                    .toList());
        });
    }

    static int rewards(Ctx c, Bot bot) {
        int total = 0;
        for (var id : REWARD_IDS) {
            total += c.count(bot, id);
        }
        return total;
    }

    static int sticks(Ctx c, Bot bot) {
        return c.main(() -> bot.player().getInventory().all(Material.STICK).values().stream().mapToInt(ItemStack::getAmount).sum());
    }

    static long xp(Ctx c, Bot bot) {
        return c.coreScalar("SELECT experience FROM life_license_progress WHERE player_uuid = ? AND license_id = 'fishing'",
                bot.id.toString());
    }

    /**
     * 라이선스를 지급하고 등급을 맞춘 뒤 첫 던지기가 바로 허용되는지 본다. 2b8a2f2(CORE-08)부터 지급 직후 등급 캐시를 읽으므로
     * "확인 중 거부"가 나오지 않는다 (2026-12-16 시나리오 정정). DB를 직접 바꾼 등급은 실제 승급처럼 등급 변경 이벤트로 다시 읽힌다.
     */
    static Bot licensed(Ctx c, String prefix, int grade, int xp) throws Exception {
        // Core DB 컨테이너는 실행 사이에 유지되므로 매번 새 플레이어를 쓴다 (첫 접속 때 라이선스가 없어야 한다).
        var name = prefix + Integer.toHexString(java.util.concurrent.ThreadLocalRandom.current().nextInt(0x1000, 0x10000));
        var p = c.join(name);
        c.console("shktown-tutorial-complete " + p.id);
        c.await(() -> c.coreScalar("SELECT COUNT(*) FROM player_licenses WHERE player_uuid = ?", p.id.toString()) == 3, T);
        c.ticks(20); // 지급 직후의 등급 읽기(9급)가 끝난 뒤에 등급을 바꾼다
        Phases.setGrade(c, p, "fishing", grade, xp); // 등급 변경 이벤트 발행 + 20틱 포함
        c.clearInventory(p);
        hold(c, p, Ctx.item(ROD, 1));
        var first = cast(c, p);
        c.run(() -> first.hook().remove());
        c.check("FISH-grade-load-" + prefix, REFS + " 3.1-4, CORE-08", !first.cancelled() && !first.vanillaCancelled(),
                "지급·등급 변경 직후 첫 던지기 허용: " + first);
        c.ticks(20);
        return p;
    }

    // ---------- fishing ----------

    static String fishing(Ctx c) throws Exception {
        // 낚시는 CraftEngine 아이템 로드 뒤에 켜진다 (FishingModule.afterItemsLoaded).
        c.await(() -> c.serverLog().contains("낚시를 켰") || c.serverLog().contains("낚시를 켜지 못했"), 90_000);
        c.scenario("FISH-A1-startup", REFS + " 4.1", () -> {
            var log = c.serverLog();
            boolean cf = c.main(() -> Bukkit.getPluginManager().isPluginEnabled("CustomFishing"));
            c.check("FISH-A1-startup", REFS + " 4.1", cf && log.contains("낚시를 켰") && !log.contains("낚시를 켜지 못했")
                            && !log.contains("미등록 CraftEngine 아이템"),
                    "CustomFishing=" + cf + ", 낚시 초기화 실패 로그 없음");
        });

        c.scenario("FISH-A2-items", "FISHING-DEC-012, REQ-013", () -> {
            var info = c.main(() -> {
                var perch = Ctx.item(PERCH, 1);
                var carp = Ctx.item(CARP, 1);
                var salmon = Ctx.item(SALMON, 1);
                boolean edible = perch.hasData(DataComponentTypes.CONSUMABLE) || perch.hasData(DataComponentTypes.FOOD)
                        || carp.hasData(DataComponentTypes.CONSUMABLE) || salmon.hasData(DataComponentTypes.CONSUMABLE);
                return edible + "/" + perch.getMaxStackSize();
            });
            c.check("FISH-A2-not-edible", "FISHING-DEC-012", info.startsWith("false/"), "섭취 컴포넌트 있음/최대 스택 = " + info);
        });

        c.scenario("FISH-B1-rod-purchase", "FISHING-REQ-014 (D3)", () -> {
            // 매번 새 플레이어: 고정 이름이면 이전 실행의 라이센스가 남아 지급 대기가 바로 통과하고, 지급 작업 중에 /낚시가 "처리 중"이 된다
            var p = c.join("s8_fishbuy" + Integer.toHexString(java.util.concurrent.ThreadLocalRandom.current().nextInt(0x1000, 0x10000)));
            c.console("shktown-tutorial-complete " + p.id);
            c.await(() -> c.coreScalar("SELECT COUNT(*) FROM player_licenses WHERE player_uuid = ?", p.id.toString()) == 3, T);
            // 접속·지급 직후 이 플레이어의 비동기 작업(PlayerTasks)이 끝나기 전에 /낚시를 치면 "처리 중"(common.busy)으로
            // 거절된다(정상 동작, 00:50·13:26 실행에서 간헐 FAIL). 이 시나리오는 구매를 보므로 "처리 중"일 때만 다시 묻는다
            // (상한 T). 다른 응답은 그대로 판정한다.
            c.clearInventory(p);
            c.setBalance(p, 100);
            // command는 기대 문구가 없으면 제한 시간을 다 기다리므로, 다시 묻는 동안은 1초씩만 기다린다.
            long until = System.currentTimeMillis() + T;
            var overview = c.command(p, "낚시", "급 · ", 1000);
            while (Ctx.has(overview, "처리 중") && !Ctx.has(overview, "급 · ") && System.currentTimeMillis() < until) {
                overview = c.command(p, "낚시", "급 · ", 1000);
            }
            var buy = c.command(p, "낚시 낚싯대구매", "구매했", T);
            c.check("FISH-B1-rod-purchase", "FISHING-REQ-014", Ctx.has(overview, "9급 · ") && c.count(p, ROD) == 1
                    && c.balance(p) == 50, "/낚시=" + overview + " 구매=" + buy + " 잔액=" + c.balance(p));
        });

        // CORE-08 운영 경로: 수동 이벤트·DB 등급 변경 없이 튜토리얼 지급만으로 첫 던지기가 허용된다 (QA 보완 2, 2026-12-16)
        c.scenario("FISH-grade-after-grant", "CORE-08, FISHING 3.1-4", () -> {
            var p = c.join("s8f_grant" + Integer.toHexString(java.util.concurrent.ThreadLocalRandom.current().nextInt(0x1000, 0x10000)));
            c.clearInventory(p);
            hold(c, p, Ctx.item(ROD, 1));
            c.console("shktown-tutorial-complete " + p.id);
            c.await(() -> c.coreScalar("SELECT COUNT(*) FROM player_licenses WHERE player_uuid = ?", p.id.toString()) == 3, T);
            // 지급 이벤트 뒤 비동기 등급 읽기만 기다린 다음 한 번만 던진다. 재시도하면 예전 "확인 중 거부 → 그때 읽기" 동작도
            // 통과하므로 CORE-08을 구분하지 못한다. 접속 때는 라이센스가 없었으므로 이 캐시는 지급 이벤트로만 채워진다
            c.ticks(40);
            var cast = cast(c, p);
            c.run(() -> cast.hook().remove());
            c.check("FISH-grade-after-grant", "CORE-08", !cast.cancelled() && !cast.vanillaCancelled(),
                    "지급 뒤 첫 던지기(1회): " + cast);
        });

        c.scenario("FISH-ground", "FISHING-REQ-016", () -> {
            var p = licensed(c, "s8f_ground", 9, 0);
            var admin = c.join("s8f_ground_adm", "shktown.mapsetup", "shktown.admin");
            boolean told = c.serverLog().contains("등록한 낚시터가 없어 어디서나 낚시할 수 있습니다");
            var spot = c.main(() -> p.player().getLocation());
            TransitProbe.registerZone(c, admin, "fishing_area_1", "fishing", spot.clone().add(-2, -2, -2), spot.clone().add(2, 3, 2));
            TransitProbe.registerZone(c, admin, "fishing_area_2", "fishing", spot.clone().add(20, -2, -2), spot.clone().add(24, 3, 2));
            var seen = new java.util.ArrayList<Boolean>();
            for (int away : new int[]{0, 22, 10}) {
                TransitProbe.stand(c, p, spot.clone().add(away, 0, 0));
                hold(c, p, Ctx.item(ROD, 1));
                var cast = cast(c, p);
                c.run(() -> cast.hook().remove());
                seen.add(!cast.cancelled() && !cast.vanillaCancelled());
                c.ticks(20);
            }
            c.commandAny(admin, "shkmap delete fishing_area_1 " + Ctx.ADMIN_REASON, 5_000, "fishing_area_1");
            c.commandAny(admin, "shkmap delete fishing_area_2 " + Ctx.ADMIN_REASON, 5_000, "fishing_area_2");
            c.ticks(20);
            var free = cast(c, p);
            c.run(() -> free.hook().remove());
            c.check("FISH-ground", "FISHING-REQ-016", told && seen.equals(List.of(true, true, false)) && !free.cancelled(),
                    "구역이 없을 때 콘솔 안내=" + told + ", 첫 구역·둘째 구역·바깥에서 던지기=" + seen + ", 구역을 지운 뒤=" + !free.cancelled());
        });

        c.scenario("FISH-real-bite", "프리알파 37번", () -> {
            // 이벤트를 흉내 내지 않고 낚싯대를 실제로 던져 물에서 입질을 기다린다. 일반 유저와 OP가 같아야 한다
            var pond = pond(c);
            var user = licensed(c, "s8f_user", 9, 0);
            var op = licensed(c, "s8f_op", 9, 0);
            c.run(() -> op.player().setOp(true));
            try {
                var seen = java.util.Map.of(user.id, new java.util.concurrent.CopyOnWriteArrayList<String>(),
                        op.id, new java.util.concurrent.CopyOnWriteArrayList<String>());
                c.run(() -> Bukkit.getPluginManager().registerEvents(new BiteLog(seen), c.plugin));
                c.run(() -> {
                    user.player().teleport(pond.clone().add(-3, 0, 0));
                    op.player().teleport(pond.clone().add(3, 0, 0));
                });
                var bites = new java.util.ArrayList<Integer>();
                for (var bot : List.of(user, op)) {
                    int bitten = 0;
                    for (int round = 0; round < 2; round++) {
                        int before = seen.get(bot.id).size();
                        hold(c, bot, Ctx.item(ROD, 1));
                        c.run(() -> bot.sendLook(0, 20));
                        c.run(bot::useMainHand);
                        java.util.function.Predicate<String> has = word -> seen.get(bot.id).stream().skip(before)
                                .anyMatch(line -> line.startsWith(word));
                        if (c.await(() -> has.test("BITE"), 25_000)) {
                            bitten++; // 미니게임은 열지 않는다: 화면을 다른 스레드에서 보내 시험용 접속이 끊긴다
                        }
                        c.run(() -> {
                            if (bot.player().getFishHook() != null) {
                                bot.player().getFishHook().remove();
                            }
                        });
                        c.ticks(20);
                    }
                    bites.add(bitten);
                }
                c.check("FISH-real-bite", "프리알파 37번", bites.equals(List.of(2, 2)),
                        "입질(일반, OP)=" + bites + " 일반=" + seen.get(user.id) + " OP=" + seen.get(op.id));
                var games = c.main(() -> net.momirealms.customfishing.api.BukkitCustomFishingPlugin.getInstance().getGameManager());
                var missing = List.of("accurate_click_bar_1_easy", "shk_hold", "shk_tension").stream()
                        .filter(id -> games.getGame(id).isEmpty()).toList();
                c.check("FISH-minigames", "FISHING 미니게임 여러 종", missing.isEmpty(), "없는 미니게임=" + missing);
            } finally {
                c.run(() -> op.player().setOp(false));
            }
        });

        // 개발자 제보 2026-12-24: 다른 곳에서 받은 안내가 새로 연 창에 보였다
        c.scenario("MENU-stale-notice", "PM 2026-12-24", () -> {
            var p = licensed(c, "s8f_stale", 9, 0);
            c.command(p, "낚시 승급", "경험치", T);
            var fresh = c.main(() -> me.clip.placeholderapi.PlaceholderAPI.setPlaceholders(p.player(), "%shktown_msg_line_1%"));
            c.ticks(20);
            c.run(() -> p.useOn(p.player().getLocation().getBlock().getRelative(0, -1, 0)));
            var later = c.main(() -> me.clip.placeholderapi.PlaceholderAPI.setPlaceholders(p.player(), "%shktown_msg_line_1%"));
            c.check("MENU-stale-notice", "PM 2026-12-24", !fresh.isBlank() && later.isBlank(),
                    "안내를 받은 직후=" + fresh + ", 블록을 클릭한 뒤=[" + later + "]");
        });

        c.scenario("MENU-material-values", "PM 2026-12-24", () -> {
            var p = licensed(c, "s8f_value", 9, 0);
            var id = c.main(() -> me.clip.placeholderapi.PlaceholderAPI.setPlaceholders(p.player(), "%shktown_status_fishing_next_1_id%"));
            c.run(() -> p.player().getInventory().addItem(Ctx.item("shktown:" + id, 7)));
            var values = c.main(() -> me.clip.placeholderapi.PlaceholderAPI.setPlaceholders(p.player(),
                    "%shktown_owned_" + id + "%/%shktown_status_fishing_next_1_have%/%shktown_status_fishing_next_1_need%"
                            + "/%shktown_status_fishing_next_state%/%shktown_status_recycling_license_history%"
                            + "/%shktown_status_recycling_license_count%"));
            c.check("MENU-material-values", "PM 2026-12-24", values.matches("7/7/[1-9]\\d*/short/no/[1-9]\\d*"), id + " → " + values);
        });

        c.scenario("FISH-C1-cast-gate", "FISHING-REQ-014, 3.1", () -> {
            var p = licensed(c, "s8f_gate", 9, 0);
            var ok = cast(c, p);
            c.check("FISH-C1-shk-rod", "3.1", !ok.cancelled() && !ok.vanillaCancelled(), "기본 낚싯대 허용: " + ok);
            result(c, p, ok.hook(), false);
            hold(c, p, new ItemStack(Material.FISHING_ROD));
            var vanilla = cast(c, p);
            c.check("FISH-C2-vanilla-rod", "FISHING-DEC-007 (D3)", vanilla.cancelled() && vanilla.vanillaCancelled(),
                    "바닐라 낚싯대 거부(CF·바닐라 이벤트 모두 취소): " + vanilla);
        });

        c.scenario("FISH-D1-catch", "FISHING-REQ-002·004·006", () -> {
            var p = licensed(c, "s8f_catch", 5, 0);
            var cast = cast(c, p);
            double adder = waitStart(c, p, cast.hook());
            boolean cancelled = result(c, p, cast.hook(), true);
            c.await(() -> xp(c, p) == 2 && rewards(c, p) >= 1, T); // 경험치 저장 뒤 다음 틱에 아이템을 준다
            int got = rewards(c, p);
            c.check("FISH-D1-wait-adder", "FISHING-REQ-004", adder == -40, "5급 대기 보정 틱 = " + adder);
            c.check("FISH-D2-success", "FISHING-REQ-002·006, DEC-001", cancelled && xp(c, p) == 2 && got >= 1
                            && sticks(c, p) == 0,
                    "CF 성공 취소=" + cancelled + " XP=" + xp(c, p) + " 보상 수=" + got);
            // 같은 결과가 다시 와도 보상하지 않는다.
            result(c, p, cast.hook(), true);
            c.ticks(40);
            c.check("FISH-D3-duplicate-result", "3.3 (중복 지급 방지)", xp(c, p) == 2 && rewards(c, p) == got,
                    "재전송 후 XP=" + xp(c, p) + " 보상 수=" + rewards(c, p));
            int worn = Phases.damage(c, p);
            var again = cast(c, p);
            waitStart(c, p, again.hook());
            result(c, p, again.hook(), false);
            // 놓쳤을 때 CustomFishing이 스스로 하는 소모
            c.run(() -> net.momirealms.customfishing.api.BukkitCustomFishingPlugin.getInstance().getItemManager()
                    .increaseDamage(p.player(), p.player().getInventory().getItemInMainHand(), 1, false));
            c.ticks(40);
            int missed = Phases.damage(c, p);
            c.check("WEAR-fishing", "프리알파 결과 78", worn == 1 && missed == 1, "한 번 낚은 뒤=" + worn + " 놓친 뒤=" + missed);
            c.check("FISH-D4-failure", "FISHING-REQ-006", xp(c, p) == 2 && rewards(c, p) == got,
                    "실패 후 XP=" + xp(c, p) + " 보상 수=" + rewards(c, p));
        });

        c.scenario("FISH-E1-float", "FISHING-REQ-008 (D5)", () -> {
            var p = licensed(c, "s8f_float", 9, 0);
            boolean toggled = rightClickRod(c, p);
            c.check("FISH-E1-toggle", "FISHING-DEC-009", toggled && floatMode(c, p) && lore(c, p).contains("낚시찌 사용: 켜짐"),
                    "전환 취소=" + toggled + " PDC=" + floatMode(c, p) + " Lore=" + lore(c, p));
            c.give(p, FLOAT, 2);
            var cast = cast(c, p);
            c.check("FISH-E2-not-at-cast", "3.2", c.count(p, FLOAT) == 2, "던질 때는 소모하지 않음: " + c.count(p, FLOAT));
            waitStart(c, p, cast.hook());
            int afterStart = c.count(p, FLOAT);
            result(c, p, cast.hook(), true);
            c.await(() -> Ctx.count(p.player(), PERCH) >= 2, T);
            c.check("FISH-E3-doubled", "FISHING-REQ-008", afterStart == 1 && c.count(p, PERCH) == 2 && xp(c, p) == 2,
                    "대기 시작 후 낚시찌=" + afterStart + " 농어=" + c.count(p, PERCH) + " XP=" + xp(c, p) + " (9급 농어 100%)");
            var failed = cast(c, p);
            waitStart(c, p, failed.hook());
            result(c, p, failed.hook(), false);
            c.ticks(20);
            c.check("FISH-E4-fail-consumes", "POL-030", c.count(p, FLOAT) == 0, "실패해도 반환 없음: " + c.count(p, FLOAT));
            var plain = cast(c, p);
            waitStart(c, p, plain.hook());
            result(c, p, plain.hook(), true);
            c.await(() -> Ctx.count(p.player(), PERCH) >= 3, T);
            c.check("FISH-E5-no-float", "FISHING-DEC-009", c.count(p, PERCH) == 3,
                    "낚시찌 없음 → 일반(1개): 농어=" + c.count(p, PERCH));
            rightClickRod(c, p);
            c.check("FISH-E6-toggle-off", "FISHING-DEC-009", !floatMode(c, p) && lore(c, p).contains("낚시찌 사용: 꺼짐"),
                    "Lore=" + lore(c, p));
        });

        c.scenario("FISH-F1-promotion", "FISHING-REQ-003", () -> {
            var p = licensed(c, "s8f_promo", 9, 2500);
            c.give(p, PERCH, 20);
            c.setBalance(p, 60_000);
            c.run(() -> p.player().saveData());
            var lines = c.commandAny(p, "낚시승급", 60_000, "승급했", "보류", "처리하지 못했", "부족");
            long grade = c.coreScalar("SELECT grade FROM life_license_progress WHERE player_uuid = ? AND license_id = 'fishing'",
                    p.id.toString());
            c.check("FISH-F1-promotion", "FISHING-REQ-003", grade == 8 && c.count(p, PERCH) == 0 && c.balance(p) == 10_000,
                    "등급=" + grade + " 농어=" + c.count(p, PERCH) + " 잔액=" + c.balance(p) + " " + lines);
        });

        c.scenario("FISH-G1-delivery", "FISHING-REQ-010, DEC-011", () -> {
            var p = licensed(c, "s8f_dlv", 9, 0);
            c.setBalance(p, 0);
            c.give(p, PERCH, 60);
            c.give(p, CARP, 10);
            var perch = c.command(p, "낚시납품 농어", "납품을 완료했", T);
            var again = c.command(p, "낚시납품 농어", "이미 완료", T);
            var carp = c.command(p, "낚시납품 잉어", "납품을 완료했", T);
            c.check("FISH-G1-delivery", "FISHING-REQ-010", c.balance(p) == 30_000 && c.count(p, PERCH) == 30
                            && c.count(p, CARP) == 0 && c.count(p, "shktown:fishing_box") == 1,
                    "잔액=" + c.balance(p) + " 농어=" + c.count(p, PERCH) + " 상자=" + c.count(p, "shktown:fishing_box")
                            + " 재납품=" + again + " " + perch + carp);
        });

        c.scenario("PS-delivery-reset", "프리알파 재검증 30", () -> PlayedScreenPhases.deliveryReset(c, licensed(c, "ps_deliver", 9, 0)));

        c.scenario("FISH-H1-shop", "FISHING-DEC-008, REQ-011", () -> {
            // 이전 단계가 남긴 상점 차단(BLOCKED)을 관리자 명령으로 해제한다 (상품 매칭만 보려는 시나리오).
            if (!"ALLOWED".equals(Phases.breakerState(c))) {
                var admin = c.join(Phases.ADMIN_NAME, Phases.ADMIN_PERMS);
                c.await(() -> "BLOCKED".equals(Phases.breakerState(c)) || "ALLOWED".equals(Phases.breakerState(c)), 90_000);
                long version = c.coreScalar("SELECT version FROM market_breaker");
                c.command(admin, "shkmarket reset " + version + " S8 낚시 상점 확인", "v", T);
                c.await(() -> "ALLOWED".equals(Phases.breakerState(c)), T);
            }
            var p = c.join("s8_fish_shop");
            c.clearInventory(p);
            c.setBalance(p, 0);
            c.run(() -> p.player().getInventory().addItem(new ItemStack(Material.SALMON, 5)));
            var vanilla = c.main(() -> sellSalmon(p.player()));
            double afterVanilla = c.balance(p);
            int vanillaLeft = c.main(() -> p.player().getInventory().all(Material.SALMON).values().stream()
                    .mapToInt(ItemStack::getAmount).sum());
            c.clearInventory(p);
            c.give(p, SALMON, 1);
            var shk = c.main(() -> sellSalmon(p.player()));
            c.check("FISH-H1-shop-match", "FISHING-DEC-008", afterVanilla == 0 && vanillaLeft == 5 && shk.equals("DONE")
                            && c.balance(p) > 0 && c.count(p, SALMON) == 0,
                    "바닐라 연어 판매=" + vanilla + "(남음 " + vanillaLeft + ", 잔액 " + afterVanilla + ") SHK 연어 판매=" + shk
                            + " 잔액=" + c.balance(p));
        });

        c.scenario("PS-fish-sale", "프리알파 재검증 41", () -> PlayedScreenPhases.fishSale(c));

        // 시연 경로(낚시) 연결: 비OP 한 계정이 낚싯대 구매 → 던지기 → 낚기 성공 → 농어 보상·XP → 상점 판매 → 잔액 증가.
        // 던지기·결과는 CustomFishing 이벤트 모사다(가짜 플레이어는 실제로 던질 수 없다). 연못 위치·클릭·NPC는 클라이언트 UNVERIFIED.
        c.scenario("ROUTE-fishing-flow", "시연 경로 낚시, FISHING-REQ-002·006·011, DEC-008", () -> {
            var p = licensed(c, "s8f_route", 9, 0);
            c.setBalance(p, 100);
            var buy = c.commandAny(p, "낚시 낚싯대구매", T, "구매했", "부족");
            var cast = cast(c, p);
            waitStart(c, p, cast.hook());
            boolean cancelled = result(c, p, cast.hook(), true);
            c.await(() -> xp(c, p) == 2 && c.count(p, PERCH) >= 1, T);
            int perch = c.count(p, PERCH);
            double before = c.balance(p);
            var sold = c.main(() -> sellProduct(p.player(), "A"));
            double after = c.balance(p);
            c.check("ROUTE-fishing-flow", "시연 경로 낚시", Ctx.has(buy, "구매했") && !cast.cancelled() && cancelled && perch >= 1
                            && xp(c, p) == 2 && sold.equals("DONE") && after > before && c.count(p, PERCH) == perch - 1,
                    "낚싯대 구매=" + buy + " 던지기 취소=" + cast.cancelled() + " 성공 처리=" + cancelled + " 농어=" + perch
                            + " XP=" + xp(c, p) + " 판매=" + sold + " 잔액 " + before + "→" + after);
        });

        // 마지막: 드레인 중 던지기 거부 (안전 종료로 서버가 꺼진다)
        var p = licensed(c, "s8f_drain", 9, 0);
        // 진행 중 작업이 없으면 서버가 곧 꺼지므로, 같은 틱에서 /shkstop 직후 던지고 결과 파일을 먼저 쓴다.
        var drained = c.main(() -> {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "shkstop S8 낚시 드레인 검증");
            Player player = p.player();
            var fish = new PlayerFishEvent(player, null, player.launchProjectile(FishHook.class), EquipmentSlot.HAND,
                    PlayerFishEvent.State.FISHING);
            var event = new RodCastEvent(fish, null);
            Bukkit.getPluginManager().callEvent(event);
            return new Cast(event.isCancelled(), fish.isCancelled(), null);
        });
        c.check("FISH-I1-drain", "3.1-1, OPERATIONS", drained.cancelled() && drained.vanillaCancelled(),
                "드레인 중 던지기: " + drained);
        c.write(c.plugin.getDataFolder().toPath().resolve("results").resolve(c.phase + ".json"));
        return "drain";
    }

    private static String sellSalmon(Player player) {
        return sellProduct(player, "C");
    }

    private static String sellProduct(Player player, String product) {
        var shop = ConfigManager.configManager.getShop("shk_fishing");
        if (shop == null) {
            throw new IllegalStateException("샌드박스 상점 shk_fishing이 없음");
        }
        return SellProductMethod.startSell(shop.getProduct(product), player, true, false, 1).getStatus().name();
    }

    /** 하늘이 트인 곳에 물을 가두고 그 북쪽 가장자리의 설 자리를 돌려준다. 남쪽(yaw 0)이 물이다. */
    private static org.bukkit.Location pond(Ctx c) {
        return c.main(() -> {
            var world = Bukkit.getWorlds().getFirst();
            int y = 120;
            for (int x = 292; x <= 308; x++) {
                for (int z = 298; z <= 324; z++) {
                    boolean water = z >= 301 && z < 324 && x > 292 && x < 308;
                    for (int dy = -3; dy <= -1; dy++) {
                        world.getBlockAt(x, y + dy, z).setType(water && dy > -3 ? Material.WATER : Material.STONE, false);
                    }
                }
            }
            for (int cx = 292 >> 4; cx <= 308 >> 4; cx++) {
                for (int cz = 298 >> 4; cz <= 324 >> 4; cz++) {
                    world.setChunkForceLoaded(cx, cz, true);
                }
            }
            return new org.bukkit.Location(world, 300.5, y, 300.5, 0, 20);
        });
    }

    /** 플레이어별 낚시 상태와 결과를 시각과 함께 적는다. */
    private record BiteLog(java.util.Map<java.util.UUID, java.util.concurrent.CopyOnWriteArrayList<String>> seen)
            implements org.bukkit.event.Listener {
        private void add(Player player, String line) {
            var lines = seen.get(player.getUniqueId());
            if (lines != null) {
                lines.add(line + "@" + Bukkit.getCurrentTick());
            }
        }

        @org.bukkit.event.EventHandler(priority = org.bukkit.event.EventPriority.MONITOR)
        public void onFish(PlayerFishEvent event) {
            add(event.getPlayer(), event.getState() + (event.isCancelled() ? " 취소됨" : ""));
        }

        @org.bukkit.event.EventHandler(priority = org.bukkit.event.EventPriority.MONITOR)
        public void onResult(FishingResultEvent event) {
            add(event.getPlayer(), "결과 " + event.getResult());
        }
    }

    // ---------- fishing-bad ----------

    static String bad(Ctx c) throws Exception {
        var p = c.join("s8_fish_bad");
        c.console("shktown-tutorial-complete " + p.id);
        c.await(() -> c.coreScalar("SELECT COUNT(*) FROM player_licenses WHERE player_uuid = ?", p.id.toString()) == 3, T);
        hold(c, p, Ctx.registered(ROD) ? Ctx.item(ROD, 1) : new ItemStack(Material.FISHING_ROD));
        var cast = cast(c, p);
        boolean resultCancelled = result(c, p, cast.hook(), true);
        var wood = c.commandAny(p, "벌목", T, "급 ·", "라이센스", "활성화되어 있지 않", "처리하지 못했");
        var fishing = c.commandAny(p, "낚시", 5_000, "급 ·", "활성화되어 있지 않", "처리하지 못했");
        var log = c.serverLog();
        c.check("FISH-BAD-guard", "FISHING-REQ-012", cast.cancelled() && cast.vanillaCancelled() && resultCancelled,
                "모듈 실패 시 시작·성공 결과 모두 차단: cast=" + cast + " result취소=" + resultCancelled);
        c.check("FISH-BAD-isolation", "FISHING-REQ-012, S9 M2", Ctx.has(wood, "급 ·") && !Ctx.has(fishing, "급 ·")
                        && log.contains("낚시를 켜지 못했"),
                "벌목=" + wood + " 낚시=" + fishing);
        return "stop";
    }
}
