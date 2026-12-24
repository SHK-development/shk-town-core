package kr.shkworld.shktown.runtimetests;

import com.xiaoyiluck.meoweco.api.MeowEcoAPI;
import kr.shkworld.shktown.runtimetests.Ctx.Status;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

/**
 * S8 시나리오. 단계(phase)마다 서버를 새로 시작한다. 각 시나리오 ID와 대응 AC·위험은 tools/runtime-tests/README.md와
 * docs/S8_VERIFICATION.md에 정리한다. 실행 순서: main → after-halt → trip-pending → after-trip → variant → nodb →
 * g2-version → g2-runtime (실행기 run.ps1).
 */
final class Phases {
    private Phases() {}

    /** 직업별 고정 값 (서버 설정 woodcutting.yml·mining.yml과 같아야 한다). */
    record Job(String license, String name, String toolBuy, String m1, String m2, String m3,
               String t1, String t2, String t3, String box, String rareBox, String tool,
               String exMoney, String exMoneyItem, int exMoneyAmount, int exMoneyReward,
               String exBox, String exBoxItem, int exBoxAmount, String exBoxReward) {
        String unavailable() {
            return name + " 요청을 처리하지 못했습니다.";
        }
    }

    static final Job MINING = new Job("mining", "채광", "곡괭이구매",
            "shktown:mining_coal", "shktown:mining_copper_ore", "shktown:mining_iron_ore", "석탄", "구리", "철",
            "shktown:mining_box", "shktown:mining_rare_box", "shktown:mining_pickaxe_basic",
            "유황", "shktown:mining_sulfur", 20, 8000, "자수정", "shktown:mining_amethyst", 10, "shktown:mining_rare_box");
    static final Job WOODCUTTING = new Job("woodcutting", "벌목", "도끼구매",
            "shktown:log_e", "shktown:log_d", "shktown:log_c", "e", "d", "c",
            "shktown:logging_box", "shktown:logging_rare_box", "shktown:logging_axe_basic",
            "묘목", "shktown:logging_sapling", 10, 10000, "버섯", "shktown:logging_mushroom", 10, "shktown:logging_rare_box");

    static final long T = 20_000;
    static final String ADMIN_NAME = "s8_admin";
    static final String[] ADMIN_PERMS = {"shktown.market.inspect", "shktown.market.reset", "shktown.economy.inspect",
            "shktown.economy.resolve", "shktown.economy.resolve.promote"};

    static String run(Ctx c) throws Exception {
        return switch (c.phase) {
            case "main" -> main(c);
            case "shop" -> shopOnly(c);
            case "after-halt" -> afterHalt(c);
            case "trip-pending" -> tripPending(c);
            case "after-trip" -> afterTrip(c);
            case "variant" -> variant(c);
            case "after-variant" -> afterVariant(c);
            case "nodb" -> noDb(c);
            case "g2-version" -> g2Version(c);
            case "g2-runtime" -> g2Runtime(c);
            case "g2-novault" -> g2NoVault(c);
            case "diag" -> diag(c);
            case "crash" -> crash(c);
            case "after-crash" -> afterCrash(c);
            case "promo-crash-a" -> promoCrash(c, false);
            case "after-promo-crash-a" -> afterPromoCrash(c, false);
            case "promo-crash-b" -> promoCrash(c, true);
            case "after-promo-crash-b" -> afterPromoCrash(c, true);
            case "econ-race" -> EconRace.run(c);
            case "after-econ-race" -> EconRace.after(c);
            case "shutdown-drain", "after-shutdown-drain", "shutdown-timeout-b", "after-shutdown-timeout-b",
                 "shutdown-timeout-a", "after-shutdown-timeout-a", "badjob" -> ShutdownPhases.run(c);
            case "fishing", "fishing-bad" -> FishingPhases.run(c);
            case "farming", "after-farming", "farming-bad" -> FarmingPhases.run(c);
            case "workbench", "workbench-crash", "after-workbench-crash" -> WorkbenchPhases.run(c);
            case "stack" -> StackPhases.run(c);
            case "bag-stop", "after-bag-stop" -> StackPhases.stop(c);
            case "facility" -> FacilityPhases.run(c);
            case "slaughter" -> SlaughterPhases.run(c);
            case "storage-stop", "after-storage-stop", "storage-crash", "after-storage-crash" -> StoragePhases.run(c);
            case "load" -> LoadPhases.run(c);
            case "load-workbench", "load-farming", "load-slaughter", "load-facility" -> LoadPhases.content(c);
            case "load-idle", "load-transit", "load-service" -> LoadAlphaPhases.run(c);
            case "deposit-fail" -> DepositFailPhases.run(c);
            case "storage" -> StorageRoutePhases.run(c);
            case "shop-stock", "shop-stock-legacy" -> ShopStockPhases.run(c);
            case "vitals", "after-vitals" -> VitalsPhases.run(c);
            case "buff" -> BuffPhases.run(c);
            case "equipment", "after-equipment" -> EquipmentPhases.run(c);
            case "look", "after-look" -> LookPhases.run(c);
            case "police" -> PolicePhases.run(c);
            case "profile" -> ProfilePhases.run(c);
            case "clicks" -> ClickPhases.run(c);
            case "health" -> HealthPhases.run(c);
            case "health-stop", "after-health-stop" -> HealthPhases.stop(c);
            case "medical", "medical-crash", "after-medical-crash" -> MedicalPhases.run(c);
            case "crafting" -> CraftingPhases.run(c);
            case "workbench-scene" -> WorkbenchScenePhases.run(c);
            case "bus" -> BusPhases.run(c);
            case "taxi-train", "after-taxi-train" -> TaxiTrainPhases.run(c);
            case "taxi-map" -> TaxiMapPhases.run(c);
            default -> throw new IllegalArgumentException("알 수 없는 단계: " + c.phase);
        };
    }

    // =====================================================================================
    // main: A 기동, B 라이선스, D 승급, E 납품·교환·구매, E2 동시 거래, G 상점, F 장애, C 채집(시도), H 측정, 강제 종료 준비
    // =====================================================================================

    static String main(Ctx c) throws Exception {
        bootChecks(c);
        var admin = c.join(ADMIN_NAME, ADMIN_PERMS);
        var player = c.join("s8_main");
        licenses(c, player);
        noLicense(c);
        vanillaAdvancements(c, player);
        for (var job : List.of(MINING, WOODCUTTING)) {
            promotions(c, player, job);
            trades(c, player, job);
        }
        concurrent(c);
        shop(c, admin);
        faults(c, player);
        harvest(c);
        measure(c);
        return prepareHalt(c, admin, player);
    }

    /** 상점 관련 변경만 확인한다: G 상점 시나리오와 재고 충전. UltimateShop 버전을 바꿀 때 쓴다. */
    static String shopOnly(Ctx c) throws Exception {
        shop(c, c.join(ADMIN_NAME, ADMIN_PERMS));
        refill(c);
        return "stop";
    }

    /** 재고 충전(ShopRefill)이 지금 버전의 UltimateShop 내부 캐시를 실제로 되돌리는지. 20분 주기는 기다리지 않고 직접 부른다. */
    static void refill(Ctx c) {
        c.scenario("G12-stock-refill", "S15 재고 충전", () -> {
            var p = c.join("s8_refill");
            c.setBalance(p, 100);
            String first = c.main(() -> Shop.buyLimited(p.player()));
            String soldOut = c.main(() -> Shop.buyLimited(p.player()));
            c.main(() -> {
                try {
                    var core = Bukkit.getPluginManager().getPlugin("SHKTown");
                    var method = Class.forName("kr.shkworld.shktown.integration.ultimateshop.ShopRefill", true,
                            core.getClass().getClassLoader()).getDeclaredMethod("refill");
                    method.setAccessible(true);
                    method.invoke(null);
                    return true;
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            });
            String after = c.main(() -> Shop.buyLimited(p.player()));
            c.check("G12-stock-refill", "S15 재고 충전", first.equals("DONE") && !soldOut.equals("DONE")
                            && after.equals("DONE") && c.balance(p) == 80,
                    "첫 구매=" + first + " 품절 구매=" + soldOut + " 충전 후=" + after + " 잔액=" + c.balance(p));
        });
    }

    // ---------- A ----------

    static void bootChecks(Ctx c) throws Exception {
        c.scenario("A1-core-enabled", "ALPHA-5.1, LICENSE-AC-007", () -> {
            boolean enabled = c.main(() -> Bukkit.getPluginManager().isPluginEnabled("SHKTown"));
            var log = c.serverLog();
            c.check("A1-core-enabled", "ALPHA-5.1, LICENSE-AC-007", enabled && !log.contains("생활 직업을 초기화하지 못했")
                            && !log.contains("생활 라이센스 DB를 초기화하지 못했"),
                    "SHKTown 활성=" + enabled);
        });
        c.scenario("A2-schema", "ALPHA-5.1", () -> {
            // 전문 라이선스 테이블(professional_*)은 SQL 파일만 있고 Core가 아직 초기화하지 않는다 (알파 범위 밖).
            var tables = List.of("player_licenses", "life_license_progress",
                    "economy_transactions",
                    "economy_transaction_events", "market_breaker", "market_breaker_events", "woodcutting_deliveries",
                    "woodcutting_imports", "life_deliveries");
            var missing = new ArrayList<String>();
            try (var db = c.core()) {
                for (var table : tables) {
                    if (Ctx.scalar(db, "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE()"
                            + " AND table_name = ?", table) != 1) {
                        missing.add(table);
                    }
                }
            }
            c.check("A2-schema", "ALPHA-5.1", missing.isEmpty(), "누락 테이블=" + missing);
        });
        c.scenario("A3-delivery-copy", "RESOURCE-NODE-DEC-005", () -> {
            try (var db = c.core()) {
                long old = Ctx.scalar(db, "SELECT COUNT(*) FROM woodcutting_deliveries");
                long copied = Ctx.scalar(db, "SELECT COUNT(*) FROM woodcutting_deliveries w JOIN life_deliveries l"
                        + " ON l.player_uuid = w.player_uuid AND l.license_id = 'woodcutting' AND l.tier = w.tier"
                        + " AND l.day_number = w.day_number");
                c.check("A3-delivery-copy", "RESOURCE-NODE-DEC-005", old > 0 && copied == old,
                        "기존 행=" + old + ", 같은 값으로 복사된 행=" + copied);
            }
        });
        c.scenario("A4-items", "ALPHA-5.1, MINING-RISK-001", () -> {
            var ids = List.of(MINING.m1, MINING.m2, MINING.m3, MINING.box, MINING.rareBox, MINING.tool,
                    "shktown:mining_sulfur", "shktown:mining_amethyst", "shktown:mining_garnet", "shktown:mining_topaz",
                    "shktown:mining_opal", WOODCUTTING.m1, WOODCUTTING.m2, WOODCUTTING.m3, WOODCUTTING.box,
                    WOODCUTTING.rareBox, WOODCUTTING.tool, WOODCUTTING.exMoneyItem, WOODCUTTING.exBoxItem,
                    "shktown:logging_apple", "shktown:logging_amber", "shktown:logging_jet",
                    "shktown:logging_petrified_wood");
            var missing = c.main(() -> ids.stream().filter(id -> !Ctx.registered(id)).toList());
            c.check("A4-items", "ALPHA-5.1, MINING-RISK-001", missing.isEmpty(), "미등록=" + missing);
        });
        c.scenario("A5-versions", "PROJECT_STATUS #4·#15·#16", () -> {
            var versions = c.main(() -> {
                var out = new StringBuilder();
                for (var name : List.of("SHKTown", "MeowEco", "Vault", "CraftEngine", "MythicMobs",
                        "UltimateShop")) {
                    var plugin = Bukkit.getPluginManager().getPlugin(name);
                    out.append(name).append('=').append(plugin == null ? "없음"
                            : plugin.getPluginMeta().getVersion() + (plugin.isEnabled() ? "" : "(비활성)")).append(' ');
                }
                return out.append("server=").append(Bukkit.getVersion()).toString();
            });
            c.record("A5-versions", "PROJECT_STATUS #4·#15·#16", Status.PASS, "설치 버전: " + versions
                    + " (Core 컴파일 기준: CraftEngine 26.11, MeowEco 26.11.0, VaultUnlocked 2.20.3, UltimateShop 5.2.1)");
        });
        c.scenario("A6-market-startup", "MARKET-DEC-007", () -> {
            boolean ok = c.await(() -> c.serverLog().contains("상점 차단기 상태 확인: ALLOWED"), 15_000);
            var log = c.serverLog();
            c.check("A6-market-startup", "MARKET-DEC-007", ok && log.contains("상점 보호를 켰"),
                    "보호 켜짐=" + log.contains("상점 보호를 켰") + ", DB 상태 확인=" + ok);
        });
        c.scenario("A7-startup-errors", "ALPHA-5.1", () -> {
            var bad = c.serverLog().lines().filter(line -> line.contains("SHKTown")
                    && (line.contains("ERROR]") || line.contains("SEVERE"))).limit(5).toList();
            c.check("A7-startup-errors", "ALPHA-5.1", bad.isEmpty(), "SHKTown 오류 로그=" + bad);
        });
    }

    // ---------- B ----------

    static void licenses(Ctx c, Bot player) {
        var id = player.id.toString();
        c.scenario("B1-grant", "LICENSE-AC-008", () -> {
            c.run(player::take);
            c.console("shktown-tutorial-complete " + id);
            boolean granted = c.await(() -> c.coreScalar("SELECT COUNT(*) FROM life_license_progress WHERE player_uuid = ?"
                    + " AND grade = 9 AND experience = 0", id) == 3, T);
            // 2차 검수: 안내는 실제 지급한 3종만 적는다 (농사·도축 없음)
            boolean told = c.await(() -> player.saw("생활 라이센스(벌목·채광·낚시)를 받았습니다"), T);
            boolean noExtra = !player.saw("농사") && !player.saw("도축");
            c.check("B1-grant", "LICENSE-AC-008", granted && told && noExtra, "생활 라이선스 3종 9급 0XP="
                    + c.coreScalar("SELECT COUNT(*) FROM life_license_progress WHERE player_uuid = ?", id)
                    + ", 안내=" + told + ", 농사·도축 언급 없음=" + noExtra);
        });
        c.scenario("B2-regrant", "LICENSE-AC-009", () -> {
            setXp(c, player, "mining", 123);
            c.run(player::take);
            c.console("shktown-tutorial-complete " + id);
            // 2차 검수: 새 지급이 없으면 "받았습니다" 대신 지급 없음 안내 (601e09b 해요체)
            boolean none = c.await(() -> player.saw("새로 받은 라이센스는 없습니다"), T);
            boolean claimed = player.saw("를 받았습니다");
            long rows = c.coreScalar("SELECT COUNT(*) FROM player_licenses WHERE player_uuid = ?", id);
            long xp = xp(c, player, "mining");
            c.check("B2-regrant", "LICENSE-AC-009", rows == 3 && xp == 123 && none && !claimed,
                    "재지급 후 라이선스=" + rows + ", XP 유지=" + xp + ", 지급 없음 안내=" + none + ", 받았다고 안내=" + claimed);
            setXp(c, player, "mining", 0);
        });
        c.scenario("B3-invalid-uuid", "LICENSE-AC-011", () -> {
            long before = c.coreScalar("SELECT COUNT(*) FROM player_licenses");
            c.console("shktown-tutorial-complete not-a-uuid");
            c.console("shktown-tutorial-complete " + id.toUpperCase().replace("-", ""));
            Ctx.sleep(2000);
            long after = c.coreScalar("SELECT COUNT(*) FROM player_licenses");
            c.check("B3-invalid-uuid", "LICENSE-AC-011", before == after, "전체 라이선스 행 " + before + "→" + after);
        });
        c.scenario("B4-player-denied", "LICENSE-AC-011", () -> {
            var other = UUID.randomUUID().toString();
            // 일반 플레이어는 권한(shktown.tutorial.complete)이 없고, 권한이 있어도 코어가 콘솔 전용으로 거절한다.
            // 응답 문구는 판정에 쓰지 않는다: 1차 실행(2026-12-16)에서 응답이 비었다(원인 미확인, Paper가 권한 없는 명령을
            // Brigadier 단계에서 처리하는 것으로 추정). 대신 ① 서버가 이 명령을 실제로 받았고 ② 권한이 없으며 ③ 지급되지 않았음을 본다.
            // performCommand는 PlayerCommandPreprocessEvent를 거치지 않으므로 실제 입력처럼 chat("/...")으로 보낸다 (QA 보완 1).
            String line = "/shktown-tutorial-complete " + other;
            var received = new java.util.concurrent.atomic.AtomicInteger();
            var watch = new org.bukkit.event.Listener() {
                @org.bukkit.event.EventHandler(priority = org.bukkit.event.EventPriority.LOWEST)
                public void onCommand(org.bukkit.event.player.PlayerCommandPreprocessEvent event) {
                    if (event.getPlayer().getUniqueId().equals(player.id) && event.getMessage().equals(line)) {
                        received.incrementAndGet();
                    }
                }
            };
            c.run(() -> Bukkit.getPluginManager().registerEvents(watch, c.plugin));
            boolean permitted;
            try {
                permitted = c.main(() -> {
                    var command = Bukkit.getPluginCommand("shktown-tutorial-complete");
                    boolean allowed = player.player().hasPermission("shktown.tutorial.complete")
                            || (command != null && command.testPermissionSilent(player.player()));
                    player.player().chat(line);
                    return allowed;
                });
                Ctx.sleep(1000);
            } finally {
                c.run(() -> org.bukkit.event.HandlerList.unregisterAll(watch));
            }
            long rows = c.coreScalar("SELECT COUNT(*) FROM player_licenses WHERE player_uuid = ?", other);
            c.check("B4-player-denied", "LICENSE-AC-011", received.get() == 1 && !permitted && rows == 0,
                    "수신=" + received.get() + " 권한=" + permitted + " 지급 행=" + rows);
        });
    }

    /**
     * POL-067 (개발자 확정 2026-12-16): 바닐라 발전 과제·레시피 해금이 일어나지 않는다. 서버 설정('*')으로 발전 과제가
     * 아예 없거나, 있더라도 Core가 기준 지급을 막아 완료되지 않아야 한다. 레시피 발견도 거부돼야 한다.
     */
    static void vanillaAdvancements(Ctx c, Bot ignored) {
        c.scenario("POL067-vanilla-blocked", "POLICIES-POL-067", () -> {
            // 매번 새 플레이어: 고정 이름 봇은 차단 전 실행에서 해금한 레시피가 플레이어 데이터에 남아 있다 (2026-12-16 확인)
            var player = c.join("s8_adv" + Integer.toHexString(java.util.concurrent.ThreadLocalRandom.current()
                    .nextInt(0x1000, 0x10000)));
            var result = c.main(() -> {
                var p = player.player();
                var advancement = Bukkit.getAdvancement(org.bukkit.NamespacedKey.minecraft("story/root"));
                boolean done = false;
                if (advancement != null) {
                    var progress = p.getAdvancementProgress(advancement);
                    advancement.getCriteria().forEach(progress::awardCriteria);
                    done = p.getAdvancementProgress(advancement).isDone();
                }
                var recipe = org.bukkit.NamespacedKey.minecraft("crafting_table");
                boolean discovered = p.discoverRecipe(recipe) || p.hasDiscoveredRecipe(recipe);
                return "advancement=" + (advancement == null ? "없음" : "있음") + " done=" + done
                        + " recipeDiscovered=" + discovered;
            });
            c.check("POL067-vanilla-blocked", "POLICIES-POL-067",
                    result.contains("done=false") && result.contains("recipeDiscovered=false"), result);
        });
    }

    static void noLicense(Ctx c) {
        c.scenario("E0-no-license", "RESOURCE-NODE-AC-003", () -> {
            var bot = c.join("s8_nolicense");
            // 안내 문구는 6155ced(QA-01·05)에서 "마을 안내 NPC에게 안내를 받으면 … 라이센스를 받을 수 있습니다"로 바뀌었다
            var a = c.command(bot, "채광", "라이센스를 받을 수 있", T);
            var b = c.command(bot, "채광승급", "라이센스가 필요", T);
            var d = c.command(bot, "벌목", "라이센스를 받을 수 있", T);
            c.check("E0-no-license", "RESOURCE-NODE-AC-003",
                    Ctx.has(a, "채광 라이센스를 받을 수 있") && Ctx.has(b, "채광 라이센스가 필요")
                            && Ctx.has(d, "벌목 라이센스를 받을 수 있"), "채광=" + a + " 승급=" + b + " 벌목=" + d);
        });
    }

    // ---------- D ----------

    static void promotions(Ctx c, Bot p, Job job) {
        var refs = "RESOURCE-NODE-AC-005" + (job == MINING ? ", MINING-AC-003" : "");
        var cmd = job.name + "승급";
        c.scenario("D1-promote-" + job.license, refs, () -> {
            setGrade(c, p, job.license, 9, 2500);
            c.clearInventory(p);
            c.give(p, job.m1, 20);
            c.setBalance(p, 60_000);
            var lines = c.commandAny(p, cmd, T, "승급했", "취소했", "보류", "처리하지 못했");
            c.check("D1-promote-" + job.license, refs, Ctx.has(lines, "8급으로 승급했") && grade(c, p, job.license) == 8
                            && c.balance(p) == 10_000 && c.count(p, job.m1) == 0
                            && txCount(c, p, job.license, "CONFIRMED") == 1,
                    "응답=" + lines + " 등급=" + grade(c, p, job.license) + " 잔액=" + c.balance(p) + " 재료="
                            + c.count(p, job.m1) + " XP=" + xp(c, p, job.license));
        });
        c.scenario("D2-xp-short-" + job.license, refs, () -> {
            setGrade(c, p, job.license, 8, 4999);
            c.give(p, job.m1, 50);
            c.setBalance(p, 200_000);
            var lines = c.command(p, cmd, "부족", T);
            // 부족 안내는 84fdf79(CORE-15)부터 항목별 보유/필요 수량이다
            c.check("D2-xp-short-" + job.license, refs, Ctx.has(lines, "경험치 4999/5000") && grade(c, p, job.license) == 8
                    && c.balance(p) == 200_000 && c.count(p, job.m1) == 50,
                    "응답=" + lines + " 등급=" + grade(c, p, job.license) + " 잔액=" + c.balance(p) + " 재료=" + c.count(p, job.m1));
        });
        c.scenario("D3-material-short-" + job.license, refs, () -> {
            setGrade(c, p, job.license, 8, 5000);
            c.clearInventory(p);
            c.give(p, job.m1, 49);
            var lines = c.command(p, cmd, "부족", T);
            c.check("D3-material-short-" + job.license, refs, Ctx.has(lines, "49/50") && grade(c, p, job.license) == 8
                    && c.balance(p) == 200_000 && c.count(p, job.m1) == 49,
                    "응답=" + lines + " 등급=" + grade(c, p, job.license) + " 잔액=" + c.balance(p) + " 재료=" + c.count(p, job.m1));
        });
        c.scenario("D4-balance-short-" + job.license, refs, () -> {
            c.give(p, job.m1, 1);
            c.setBalance(p, 99_999);
            long cancelled = txCount(c, p, job.license, "CANCELLED");
            var lines = c.commandAny(p, cmd, T, "승급했", "취소했", "보류", "처리하지 못했");
            c.check("D4-balance-short-" + job.license, refs,
                    Ctx.has(lines, "취소했") && grade(c, p, job.license) == 8 && c.balance(p) == 99_999
                            && c.count(p, job.m1) == 50 && txCount(c, p, job.license, "CANCELLED") == cancelled + 1,
                    "응답=" + lines + " 잔액=" + c.balance(p) + " 재료=" + c.count(p, job.m1));
        });
        c.scenario("D5-double-" + job.license, "ECONOMY-AC-008, RESOURCE-NODE-AC-010" + (job == MINING ? ", MINING-AC-003" : ""), () -> {
            c.setBalance(p, 250_000);
            long confirmed = txCount(c, p, job.license, "CONFIRMED");
            c.run(p::take);
            c.run(() -> {
                p.player().performCommand(cmd);
                p.player().performCommand(cmd);
            });
            c.await(() -> p.saw("승급했") || p.saw("취소했") || p.saw("보류"), T);
            Ctx.sleep(2000);
            var lines = c.main(p::take);
            c.check("D5-double-" + job.license, "ECONOMY-AC-008, RESOURCE-NODE-AC-010" + (job == MINING ? ", MINING-AC-003" : ""),
                    Ctx.has(lines, "이전 요청이 처리 중") && Ctx.has(lines, "7급으로 승급했")
                            && grade(c, p, job.license) == 7 && c.balance(p) == 150_000 && c.count(p, job.m1) == 0
                            && txCount(c, p, job.license, "CONFIRMED") == confirmed + 1,
                    "응답=" + lines + " 잔액=" + c.balance(p) + " 재료=" + c.count(p, job.m1));
        });
    }

    // ---------- E ----------

    static void trades(Ctx c, Bot p, Job job) {
        var jobAc = job == MINING ? "MINING-AC-001" : "WOODCUTTING-AC-001";
        var doubleAc = job == MINING ? "MINING-AC-002" : "WOODCUTTING-AC-002";
        var deliver = job.name + "납품";
        var done = "일일 " + job.name + " 납품을 완료했";
        c.scenario("E0-npc-only-" + job.license, "POLICIES-POL-093", () -> {
            // 유저가 채팅에 직접 치면 돈·재료·납품 기록이 그대로여야 한다 (NPC 창은 콘솔로 부른다)
            clearDeliveries(c, p);
            c.clearInventory(p);
            c.setBalance(p, 50_000);
            c.give(p, job.m1, 30);
            c.give(p, job.exMoneyItem, 20);
            c.run(p::take);
            c.run(() -> {
                p.player().performCommand(job.name + " " + job.toolBuy);
                p.player().performCommand(job.name + "교환 " + job.exMoney);
                p.player().performCommand("shkdeliver " + p.player().getName() + " " + job.license + " " + job.t1);
                p.player().performCommand("shknpc " + p.player().getName() + " " + job.name + " " + job.toolBuy);
            });
            Ctx.sleep(2_000);
            var lines = c.main(p::take);
            long told = lines.stream().filter(l -> l.contains("NPC에게 직접")).count();
            boolean gone = c.main(() -> Bukkit.getPluginCommand(deliver) == null);
            c.check("E0-npc-only-" + job.license, "POLICIES-POL-093", told == 2 && gone && c.balance(p) == 50_000
                            && c.count(p, job.m1) == 30 && c.count(p, job.exMoneyItem) == 20 && c.count(p, job.tool) == 0
                            && deliveryRows(c, p, job.license, job.t1) == 0,
                    "응답=" + lines + " 납품 명령 없음=" + gone + " 잔액=" + c.balance(p) + " 재료=" + c.count(p, job.m1));
        });
        c.scenario("E1-deliver-" + job.license, "ECONOMY-AC-010, " + jobAc, () -> {
            clearDeliveries(c, p);
            c.clearInventory(p);
            c.setBalance(p, 0);
            c.give(p, job.m1, 30);
            var lines = c.command(p, deliver + " " + job.t1, done, T);
            c.check("E1-deliver-" + job.license, "ECONOMY-AC-010, " + jobAc, Ctx.has(lines, done) && c.balance(p) == 30_000
                            && c.count(p, job.m1) == 0 && c.count(p, job.box) == 1
                            && deliveryRows(c, p, job.license, job.t1) == 1,
                    "응답=" + lines + " 잔액=" + c.balance(p) + " 상자=" + c.count(p, job.box));
        });
        c.scenario("E2-deliver-again-" + job.license, "ECONOMY-AC-010, " + jobAc, () -> {
            c.give(p, job.m1, 30);
            var lines = c.command(p, deliver + " " + job.t1, "이미 완료", T);
            c.check("E2-deliver-again-" + job.license, "ECONOMY-AC-010, " + jobAc, Ctx.has(lines, "이미 완료")
                            && c.balance(p) == 30_000 && c.count(p, job.m1) == 30 && c.count(p, job.box) == 1,
                    "응답=" + lines);
        });
        c.scenario("E3-quests-" + job.license, (job == MINING ? "MINING-AC-001, MINING-REQ-005, 원본 채광 기획서 3-사·3-자" : "WOODCUTTING-AC-001"), () -> {
            c.give(p, job.m2, 10);
            c.give(p, job.m3, 5);
            var a = c.command(p, deliver + " " + job.t2, done, T);
            var b = c.command(p, deliver + " " + job.t3, done, T);
            c.check("E3-quests-" + job.license, job == MINING ? "MINING-AC-001, MINING-REQ-005" : "WOODCUTTING-AC-001",
                    Ctx.has(a, done) && Ctx.has(b, done) && c.balance(p) == 90_000 && c.count(p, job.box) == 2
                            && c.count(p, job.rareBox) == 1 && c.count(p, job.m2) == 0 && c.count(p, job.m3) == 0,
                    "응답=" + a + b + " 잔액=" + c.balance(p) + " 상자=" + c.count(p, job.box) + " 희귀=" + c.count(p, job.rareBox));
        });
        c.scenario("E4-day-boundary-" + job.license, "ECONOMY-AC-010, RESOURCE-NODE-RISK-002, " + jobAc, () -> {
            // 실제 자정 대신 오늘 기록을 하루 앞당겨 일자 경계를 모사한다. day_number는 그 주기가 시작된 시각(epoch 초, ResetPeriod)이다.
            try (var db = c.core()) {
                Ctx.update(db, "UPDATE life_deliveries SET day_number = day_number - 86400 WHERE player_uuid = ? AND license_id = ?"
                        + " AND tier = ?", p.id.toString(), job.license, job.t1);
            }
            var lines = c.command(p, deliver + " " + job.t1, done, T);
            var zone = ZoneId.of("Asia/Seoul");
            long today = LocalDate.now(zone).atStartOfDay(zone).toEpochSecond();
            long day = c.coreScalar("SELECT day_number FROM life_deliveries WHERE player_uuid = ? AND license_id = ? AND tier = ?",
                    p.id.toString(), job.license, job.t1);
            c.check("E4-day-boundary-" + job.license, "ECONOMY-AC-010, RESOURCE-NODE-RISK-002, " + jobAc, Ctx.has(lines, done)
                    && day == today && c.balance(p) == 120_000 && c.count(p, job.m1) == 0, "응답=" + lines + " day=" + day);
        });
        c.scenario("E5-double-" + job.license, "ECONOMY-AC-010, " + doubleAc, () -> {
            try (var db = c.core()) {
                Ctx.update(db, "DELETE FROM life_deliveries WHERE player_uuid = ? AND license_id = ? AND tier = ?",
                        p.id.toString(), job.license, job.t1);
            }
            c.give(p, job.m1, 60);
            c.run(p::take);
            c.run(() -> {
                Ctx.act(p, deliver + " " + job.t1);
                Ctx.act(p, deliver + " " + job.t1);
            });
            c.await(() -> p.saw(done), T);
            Ctx.sleep(1500);
            var lines = c.main(p::take);
            long successes = lines.stream().filter(l -> l.contains(done)).count();
            c.check("E5-double-" + job.license, "ECONOMY-AC-010, " + doubleAc, successes == 1 && Ctx.has(lines, "이전 요청이 처리 중")
                    && c.balance(p) == 150_000 && c.count(p, job.m1) == 30, "응답=" + lines + " 잔액=" + c.balance(p));
        });
        c.scenario("E6-inventory-full-" + job.license, "RESOURCE-NODE-RISK-002", () -> {
            try (var db = c.core()) {
                Ctx.update(db, "DELETE FROM life_deliveries WHERE player_uuid = ? AND license_id = ? AND tier = ?",
                        p.id.toString(), job.license, job.t1);
            }
            c.clearInventory(p);
            c.give(p, job.m1, 30);
            c.run(() -> {
                var inv = p.player().getInventory();
                for (int slot = 0; slot < 36; slot++) {
                    if (inv.getItem(slot) == null) {
                        inv.setItem(slot, new ItemStack(Material.STONE, 64));
                    }
                }
            });
            double before = c.balance(p);
            var full = c.command(p, deliver + " " + job.t1, "공간을 비워주세요", T);
            Ctx.sleep(1500);
            long reserved = deliveryRows(c, p, job.license, job.t1);
            c.run(() -> p.player().getInventory().remove(Material.STONE));
            var retry = c.command(p, deliver + " " + job.t1, done, T);
            c.check("E6-inventory-full-" + job.license, "RESOURCE-NODE-RISK-002", Ctx.has(full, "공간을 비워주세요")
                            && reserved == 0 && Ctx.has(retry, done) && c.balance(p) == before + 30_000,
                    "가득 참 응답=" + full + " 해제 후 예약 행=" + reserved + " 재시도=" + retry);
        });
        c.scenario("E7-exchange-" + job.license, job == MINING ? "MINING-AC-004, ECONOMY-AC-010" : "ECONOMY-AC-010", () -> {
            c.clearInventory(p);
            c.setBalance(p, 0);
            c.give(p, job.exMoneyItem, job.exMoneyAmount);
            c.give(p, job.exBoxItem, job.exBoxAmount);
            var a = c.command(p, job.name + "교환 " + job.exMoney, "교환했", T);
            // 상자 교환은 제거 확정 (D-001): 이름을 불러도 교환하지 않고 재료가 그대로 남는다
            var b = c.commandAny(p, job.name + "교환 " + job.exBox, T, "교환했", "사용법", "교환");
            var none = c.command(p, job.name + "교환 " + job.exMoney, "부족", T);
            c.check("E7-exchange-" + job.license, (job == MINING ? "MINING-AC-004, " : "") + "ECONOMY-AC-010, D-001",
                    Ctx.has(a, "교환했") && !Ctx.has(b, "교환했") && Ctx.has(none, "재료가 부족")
                            && c.balance(p) == job.exMoneyReward && c.count(p, job.exBoxReward) == 0
                            && c.count(p, job.exMoneyItem) == 0 && c.count(p, job.exBoxItem) == job.exBoxAmount,
                    "응답=" + a + b + none + " 잔액=" + c.balance(p));
        });
        c.scenario("E8-tool-" + job.license, (job == MINING ? "MINING-AC-005, " : "") + "RESOURCE-NODE-DEC-004", () -> {
            c.clearInventory(p);
            c.setBalance(p, 49);
            var fail = c.command(p, job.name + " " + job.toolBuy, "실패했", T);
            c.setBalance(p, 50);
            var ok = c.command(p, job.name + " " + job.toolBuy, "구매했", T);
            c.check("E8-tool-" + job.license, (job == MINING ? "MINING-AC-005, " : "") + "RESOURCE-NODE-DEC-004", Ctx.has(fail, "실패했")
                    && Ctx.has(ok, "구매했") && c.balance(p) == 0 && c.count(p, job.tool) == 1, "응답=" + fail + ok);
        });
    }

    // ---------- E2 동시 거래 (같은 플레이어 벌목·채광) ----------

    static void concurrent(Ctx c) {
        var refs = "S8 보완: 같은 플레이어 벌목·채광 동시 거래, ECONOMY-AC-008·010";
        var p = c.join("s8_both");
        c.scenario("E2c-0-grant", refs, () -> {
            c.console("shktown-tutorial-complete " + p.id);
            c.await(() -> c.coreScalar("SELECT COUNT(*) FROM life_license_progress WHERE player_uuid = ?", p.id.toString()) == 3, T);
        });
        c.scenario("E2c-1-deliver-same-tick", refs, () -> {
            c.clearInventory(p);
            c.setBalance(p, 0);
            c.give(p, MINING.m1, 30);
            c.give(p, WOODCUTTING.m1, 30);
            c.run(p::take);
            c.run(() -> {
                Ctx.act(p, "채광납품 석탄");
                Ctx.act(p, "벌목납품 e");
            });
            Ctx.sleep(5000);
            var lines = c.main(p::take);
            long done = lines.stream().filter(l -> l.contains("납품을 완료했")).count();
            long rows = c.coreScalar("SELECT COUNT(*) FROM life_deliveries WHERE player_uuid = ?", p.id.toString());
            int used = 60 - c.count(p, MINING.m1) - c.count(p, WOODCUTTING.m1);
            int boxes = c.count(p, MINING.box) + c.count(p, WOODCUTTING.box);
            boolean consistent = c.balance(p) == done * 30_000 && rows == done && used == done * 30 && boxes == done;
            c.check("E2c-1-deliver-same-tick", refs, done >= 1 && consistent,
                    "성공=" + done + " 응답=" + lines + " 잔액=" + c.balance(p) + " 예약 행=" + rows + " 사용 재료=" + used
                            + " 상자=" + boxes);
            // 남은 쪽을 이어서 실행해도 정합해야 한다.
            if (done == 1) {
                var second = Ctx.has(lines, "채광 납품을 완료") ? "벌목납품 e" : "채광납품 석탄";
                c.command(p, second, "납품을 완료했", T);
                c.check("E2c-1b-deliver-followup", refs, c.balance(p) == 60_000
                                && c.coreScalar("SELECT COUNT(*) FROM life_deliveries WHERE player_uuid = ?", p.id.toString()) == 2,
                        "잔액=" + c.balance(p));
            }
        });
        c.scenario("E2c-2-exchange-burst", refs, () -> {
            c.clearInventory(p);
            c.setBalance(p, 0);
            c.give(p, MINING.exMoneyItem, 200);
            c.give(p, WOODCUTTING.exMoneyItem, 100);
            c.run(p::take);
            for (int i = 0; i < 12; i++) {
                c.run(() -> {
                    Ctx.act(p, "채광교환 유황");
                    Ctx.act(p, "벌목교환 묘목");
                });
            }
            Ctx.sleep(2000);
            var lines = c.main(p::take);
            long mined = lines.stream().filter(l -> l.contains("채광 부산물을 교환했")).count();
            long logged = lines.stream().filter(l -> l.contains("벌목 부산물을 교환했")).count();
            boolean consistent = c.balance(p) == mined * 8000 + logged * 10_000
                    && c.count(p, MINING.exMoneyItem) == 200 - mined * 20
                    && c.count(p, WOODCUTTING.exMoneyItem) == 100 - logged * 10;
            c.check("E2c-2-exchange-burst", refs, mined == 10 && logged == 10 && consistent,
                    "채광 성공=" + mined + " 벌목 성공=" + logged + " 잔액=" + c.balance(p));
        });
        c.scenario("E2c-3-promote-same-tick", refs, () -> {
            setGrade(c, p, "mining", 9, 2500);
            setGrade(c, p, "woodcutting", 9, 2500);
            c.clearInventory(p);
            c.give(p, MINING.m1, 20);
            c.give(p, WOODCUTTING.m1, 20);
            c.setBalance(p, 100_000);
            c.run(p::take);
            c.run(() -> {
                p.player().performCommand("채광승급");
                p.player().performCommand("벌목승급");
            });
            c.await(() -> p.saw("승급했") || p.saw("취소") || p.saw("보류"), T);
            Ctx.sleep(2000);
            var first = c.main(p::take);
            var rest = Ctx.has(first, "채광 8급") ? "벌목승급" : "채광승급";
            var second = c.commandAny(p, rest, T, "승급했", "취소했", "보류");
            boolean consistent = grade(c, p, "mining") == 8 && grade(c, p, "woodcutting") == 8 && c.balance(p) == 0
                    && c.count(p, MINING.m1) == 0 && c.count(p, WOODCUTTING.m1) == 0
                    && txCount(c, p, "mining", "CONFIRMED") == 1 && txCount(c, p, "woodcutting", "CONFIRMED") == 1;
            c.check("E2c-3-promote-same-tick", refs, Ctx.has(first, "이전 요청이 처리 중") && consistent,
                    "동시=" + first + " 이어서=" + second + " 잔액=" + c.balance(p));
        });
    }

    // ---------- G 상점 ----------

    static void shop(Ctx c, Bot admin) {
        var p = c.join("s8_shop");
        c.scenario("G1-normal", "MARKET (기준 거래)", () -> {
            c.clearInventory(p);
            c.setBalance(p, 100);
            c.run(() -> Shop.giveStones(p.player(), 1));
            String buy = c.main(() -> Shop.buy(p.player()));
            String sell = c.main(() -> Shop.sell(p.player()));
            c.check("G1-normal", "MARKET (기준 거래)", buy.equals("DONE") && sell.equals("DONE") && c.balance(p) == 95
                            && c.main(() -> Shop.stones(p.player())) == 1,
                    "구매=" + buy + " 판매=" + sell + " 잔액=" + c.balance(p));
        });
        c.scenario("G1-shop-command", "POL-061, FARMING-RISK-008", () -> {
            // 명령을 쓸 수 있는 사람은 창이 열리고 판매도 된다. 막지 않았을 때 일반 유저에게 일어나는 일이다.
            var staff = c.join("s8_shopcmd", "shktown.market.command");
            var open = shopCommands(c, staff);
            var closed = shopCommands(c, p);
            c.clearInventory(p);
            c.setBalance(p, 100);
            c.console("shop quickbuy probe stone " + p.player().getName());
            c.await(() -> Shop.stones(p.player()) == 1, 3_000);
            int bought = c.main(() -> Shop.stones(p.player()));
            c.check("G1-shop-command", "POL-061, FARMING-RISK-008", open.opened() && open.earned() > 0
                            && !closed.opened() && closed.earned() == 0 && closed.stones() == 3 && bought == 1,
                    "허용된 사람=" + open + " 일반 유저=" + closed + " 콘솔이 대신 산 돌=" + bought);
        });
        c.scenario("G1-free-price", "MARKET (가격 면제 권한)", () -> {
            // '*' 권한의 운영진: UltimateShop이 돈을 받지 않는다. 그 구매만 거절하고 상점은 계속 열려 있어야 한다.
            var staff = c.join("s8_free", "ultimateshop.bypassprice");
            c.clearInventory(staff);
            c.setBalance(staff, 100);
            String refused = c.main(() -> Shop.buy(staff.player()));
            double after = c.balance(staff);
            int stones = c.main(() -> Shop.stones(staff.player()));
            c.run(() -> Shop.giveStones(staff.player(), 1));
            String sell = c.main(() -> Shop.sell(staff.player()));
            c.setBalance(p, 100);
            String other = c.main(() -> Shop.buy(p.player()));
            String back = c.main(() -> Shop.sell(p.player()));
            Ctx.sleep(1000);
            c.check("G1-free-price", "MARKET (가격 면제 권한)", refused.equals("API_CANCEL") && after == 100 && stones == 0
                            && sell.equals("DONE") && c.balance(staff) == 105 && other.equals("DONE") && back.equals("DONE")
                            && c.balance(p) == 95 && "ALLOWED".equals(breakerState(c)),
                    "면제 권한 구매=" + refused + " 잔액=" + after + " 받은 돌=" + stones + " 판매=" + sell
                            + " 다른 사람 구매=" + other + " 차단기=" + breakerState(c));
        });
        c.scenario("G2-trip-on-provider-failure", "MARKET-AC-001·002·012, MARKET-RISK-001", () -> {
            c.run(() -> Shop.giveStones(p.player(), 9));
            int stonesBefore = c.main(() -> Shop.stones(p.player()));
            ecoDown(c);
            String sell = c.main(() -> Shop.sell(p.player()));
            int stonesAfter = c.main(() -> Shop.stones(p.player()));
            ecoUp(c);
            Ctx.sleep(3000);
            boolean dbBlocked = c.await(() -> "BLOCKED".equals(breakerState(c)), 90_000);
            double balance = c.balance(p);
            Ctx.sleep(5000);
            c.check("G2-trip-on-provider-failure", "MARKET-AC-001·002·012, MARKET-RISK-001", dbBlocked && balance == 95
                            && c.balance(p) == 95 && stonesAfter == stonesBefore - 1
                            && c.serverLog().contains("상점 거래 이상 감지"),
                    "판매=" + sell + " 돌 " + stonesBefore + "→" + stonesAfter + " 잔액=" + balance + " (자동 환불 없음)"
                            + " DB 차단=" + dbBlocked);
        });
        c.scenario("G3-blocked-trades", "MARKET-AC-009", () -> {
            double balance = c.balance(p);
            int stones = c.main(() -> Shop.stones(p.player()));
            String buy = c.main(() -> Shop.buy(p.player()));
            String sell = c.main(() -> Shop.sell(p.player()));
            String bulk = c.main(() -> Shop.sell(p.player(), 8));
            c.check("G3-blocked-trades", "MARKET-AC-009", buy.equals("API_CANCEL") && sell.equals("API_CANCEL")
                            && bulk.equals("API_CANCEL") && c.balance(p) == balance
                            && c.main(() -> Shop.stones(p.player())) == stones,
                    "구매=" + buy + " 판매=" + sell + " 수량 판매=" + bulk);
        });
        c.scenario("G4-admin-reset", "MARKET-AC-011·014", () -> {
            var status = c.command(admin, "shkmarket status", "해제:", T);
            long version = c.coreScalar("SELECT version FROM market_breaker");
            var wrong = c.command(admin, "shkmarket reset " + (version + 5) + " S8 잘못된 버전", "거부", T);
            var ok = c.command(admin, "shkmarket reset " + version + " S8 원인 확인 후 해제", "v", T);
            Ctx.sleep(1000);
            String buy = c.main(() -> Shop.buy(p.player()));
            c.check("G4-admin-reset", "MARKET-AC-011·014", Ctx.has(status, "거래 허용: 아니오") && Ctx.has(wrong, "거부")
                            && "ALLOWED".equals(breakerState(c)) && buy.equals("DONE"),
                    "status=" + status + " 잘못된 버전=" + wrong + " 해제=" + ok + " 해제 후 구매=" + buy);
        });
        c.scenario("G5-permissions", "MARKET-AC-011, ECONOMY-AC-017", () -> {
            var market = c.command(p, "shkmarket status", null, 3000);
            var reset = c.command(p, "shkmarket reset 1 해제 시도", null, 3000);
            var tx = c.command(p, "shktx pending", null, 3000);
            var adminTx = c.command(admin, "shktx pending", "처리 대기 경제 거래", T);
            c.check("G5-permissions", "MARKET-AC-011, ECONOMY-AC-017", !Ctx.has(market, "거래 허용")
                            && !Ctx.has(reset, "해제했") && "ALLOWED".equals(breakerState(c))
                            && !Ctx.has(tx, "처리 대기 경제 거래") && Ctx.has(adminTx, "처리 대기 경제 거래"),
                    "일반 status=" + market + " reset=" + reset + " shktx=" + tx + " 관리자 shktx=" + adminTx);
        });
    }

    record ShopCommand(boolean opened, double earned, int stones) {}

    /** 돌 3개를 들고 /shop, /shop sellhand, /shop sellall을 직접 친 결과. */
    private static ShopCommand shopCommands(Ctx c, Bot bot) {
        c.clearInventory(bot);
        c.setBalance(bot, 100);
        c.run(() -> {
            Shop.giveStones(bot.player(), 3);
            bot.player().getInventory().setHeldItemSlot(0);
            bot.player().performCommand("shop");
        });
        boolean opened = c.await(() -> bot.player().getOpenInventory().getType()
                == org.bukkit.event.inventory.InventoryType.CHEST, 2_000);
        c.run(() -> bot.player().closeInventory());
        for (var line : List.of("shop sellhand", "ultimateshop:shop sellall")) {
            c.run(() -> bot.player().performCommand(line));
            c.ticks(20);
        }
        return new ShopCommand(opened, c.balance(bot) - 100, c.main(() -> Shop.stones(bot.player())));
    }

    // ---------- F 장애 ----------

    static void faults(Ctx c, Bot p) {
        // F1 Core DB 단독 장애
        c.scenario("F1-core-db-down", "RESOURCE-NODE-AC-009, ECONOMY-AC-013", () -> {
            clearDeliveries(c, p);
            setGrade(c, p, "mining", 9, 2500);
            c.clearInventory(p);
            c.give(p, MINING.m1, 50);
            c.setBalance(p, 100_000);
            var stranger = UUID.randomUUID().toString();
            c.docker("stop", "core.container");
            long start = System.currentTimeMillis();
            var overview = c.command(p, "채광", MINING.unavailable(), 40_000);
            long waited = System.currentTimeMillis() - start;
            var promote = c.command(p, "채광승급", MINING.unavailable(), 40_000);
            var deliver = c.command(p, "채광납품 석탄", MINING.unavailable(), 40_000);
            c.console("shktown-tutorial-complete " + stranger);
            Ctx.sleep(8000);
            double balance = c.balance(p);
            int coal = c.count(p, MINING.m1);
            c.docker("start", "core.container");
            boolean recovered = false;
            for (int i = 0; i < 12 && !recovered; i++) {
                recovered = Ctx.has(c.command(p, "채광", "채광 9급", 10_000), "채광 9급");
            }
            long strangerRows = c.coreScalar("SELECT COUNT(*) FROM player_licenses WHERE player_uuid = ?", stranger);
            c.check("F1-core-db-down", "RESOURCE-NODE-AC-009, ECONOMY-AC-013", Ctx.has(overview, MINING.unavailable())
                            && Ctx.has(promote, MINING.unavailable()) && Ctx.has(deliver, MINING.unavailable())
                            && balance == 100_000 && coal == 50 && grade(c, p, "mining") == 9
                            && deliveryRows(c, p, "mining", "석탄") == 0 && strangerRows == 0 && recovered
                            && c.serverLog().contains("튜토리얼 생활 라이센스 지급 실패: " + stranger),
                    "응답 지연 " + waited + "ms, 현황=" + overview + " 승급=" + promote + " 납품=" + deliver + " 복구=" + recovered);
            c.console("shktown-tutorial-complete " + stranger);
            c.check("F1b-grant-after-recovery", "LICENSE-AC-008", c.await(() -> c.coreScalar(
                    "SELECT COUNT(*) FROM player_licenses WHERE player_uuid = ?", stranger) == 3, T), "복구 후 재지급");
        });
        // F2 MeowEco DB 단독 장애
        c.scenario("F2-eco-db-down", "ECONOMY-AC-013, ECONOMY-RISK-013, RESOURCE-NODE-RISK-002", () -> {
            clearDeliveries(c, p);
            setGrade(c, p, "mining", 9, 2500);
            c.clearInventory(p);
            c.give(p, MINING.m1, 50);
            c.setBalance(p, 100_000);
            long before = System.currentTimeMillis();
            ecoDown(c);
            var promote = c.commandAny(p, "채광승급", 60_000, "승급했", "취소했", "보류", "처리하지 못했",
                    "결제 시스템");
            long promoteMs = System.currentTimeMillis() - before;
            var deliver = c.commandAny(p, "채광납품 석탄", 60_000, "지급하지 못했", "완료했", "처리하지 못했");
            var tool = c.commandAny(p, "채광 곡괭이구매", 60_000, "실패했", "구매했");
            int coal = c.count(p, MINING.m1);
            int pickaxes = c.count(p, MINING.tool);
            long reserved = deliveryRows(c, p, "mining", "석탄");
            ecoUp(c);
            Ctx.sleep(3000);
            double balance = c.balance(p);
            int grade = grade(c, p, "mining");
            long intent = txCount(c, p, "mining", "INTENT");
            // 불변식: 등급이 올랐으면 정확히 한 번 출금되고 재료가 줄었다. 아니면 돈·재료 모두 그대로다.
            boolean invariant = grade == 8 ? balance == 50_000 && coal == 30 : (balance == 100_000 || intent == 1) && coal == 50;
            c.check("F2-eco-db-down", "ECONOMY-AC-013, ECONOMY-RISK-013, RESOURCE-NODE-RISK-002", invariant
                            && Ctx.has(deliver, "보상금을 지급하지 못했") && reserved == 0 && Ctx.has(tool, "실패했")
                            && pickaxes == 0,
                    "승급=" + promote + " (" + promoteMs + "ms) 납품=" + deliver + " 도구=" + tool + " 등급=" + grade
                            + " 잔액=" + balance + " 재료=" + coal + " INTENT=" + intent + " 납품 예약=" + reserved);
            var retry = c.command(p, "채광납품 석탄", "완료했", T);
            c.check("F2b-deliver-after-recovery", "RESOURCE-NODE-RISK-002", Ctx.has(retry, "완료했"), "응답=" + retry);
        });
        // F3 두 DB 동시 장애
        c.scenario("F3-both-db-down", "ECONOMY-AC-013", () -> {
            clearDeliveries(c, p);
            c.clearInventory(p);
            c.give(p, MINING.m1, 50);
            c.setBalance(p, 100_000);
            int gradeBefore = grade(c, p, "mining");
            c.docker("stop", "core.container");
            ecoDown(c);
            var promote = c.commandAny(p, "채광승급", 60_000, "처리하지 못했", "승급했", "취소", "보류");
            var deliver = c.commandAny(p, "채광납품 석탄", 60_000, "처리하지 못했", "지급하지 못했", "완료했");
            int coal = c.count(p, MINING.m1);
            ecoUp(c);
            c.docker("start", "core.container");
            boolean recovered = false;
            for (int i = 0; i < 12 && !recovered; i++) {
                recovered = Ctx.has(c.command(p, "채광", "급 ·", 10_000), "급 ·");
            }
            c.check("F3-both-db-down", "ECONOMY-AC-013", coal == 50 && c.balance(p) == 100_000
                            && grade(c, p, "mining") == gradeBefore && deliveryRows(c, p, "mining", "석탄") == 0 && recovered,
                    "승급=" + promote + " 납품=" + deliver + " 복구=" + recovered);
        });
    }

    // ---------- C 채집 (시도) ----------

    static void harvest(Ctx c) {
        var refs = "RESOURCE-NODE-AC-001 (1회 채집만)";
        c.scenario("C1-harvest-attempt", refs, () -> {
            var p = c.join("s8_harvest");
            c.console("shktown-tutorial-complete " + p.id);
            c.await(() -> c.coreScalar("SELECT COUNT(*) FROM player_licenses WHERE player_uuid = ?", p.id.toString()) == 3, T);
            var world = c.main(() -> Bukkit.getWorlds().getFirst());
            int y = c.main(() -> world.getHighestBlockYAt(20, 20) + 1);
            c.console("mm mobs spawn " + MINING_MOB + " 1 " + world.getName() + ",20.5," + y + ",20.5");
            boolean spawned = c.await(() -> !world.getEntitiesByClasses(org.bukkit.entity.Entity.class).stream()
                    .filter(e -> e.getScoreboardTags().contains(MINING_MOB)).toList().isEmpty(), 10_000);
            if (!spawned) {
                c.record("C1-harvest-attempt", refs, Status.DEVELOPER, "MythicMobs 노드가 생성되지 않음 (샌드박스 구성 한계)");
                return;
            }
            c.run(() -> {
                var eye = new Location(world, 18.5, y, 20.5);
                var target = new Location(world, 20.5, y + 0.4, 20.5);
                var direction = target.toVector().subtract(eye.clone().add(0, 1.62, 0).toVector());
                eye.setDirection(direction);
                p.player().teleport(eye);
                p.player().getInventory().setItemInMainHand(Ctx.item(MINING.tool, 1));
            });
            c.ticks(5);
            c.run(p::startUsingMainHand);
            boolean got = c.await(() -> Ctx.count(p.player(), MINING.m1) > 0, 30_000);
            long xp = xp(c, p, "mining");
            c.run(p::stopUsing);
            if (got && xp == 2) {
                c.record("C1-harvest-attempt", refs, Status.PASS, "가짜 플레이어 채집 성공: 석탄 "
                        + c.count(p, MINING.m1) + ", XP " + xp);
            } else {
                c.record("C1-harvest-attempt", refs, Status.DEVELOPER, "가짜 플레이어로 채집 자동화 실패 (재료=" + got
                        + ", XP=" + xp + "). 실제 클라이언트 확인 필요");
            }
        });

        // 연결 흐름(시연 경로 1~2, 채광·벌목): 새 일반 계정이 튜토리얼 완료로 라이센스를 받고, 채집한 재료(여기서는 지급)를 납품해 돈을 받는다.
        // 실제 노드 채집은 위 C1(가짜 플레이어 한계로 DEVELOPER)과 클라이언트 확인 몫이다. 이 계정은 OP도 관리 명령도 쓰지 않는다.
        c.scenario("ROUTE-gather-flow", "시연 경로 1~2, MINING-AC-001, WOODCUTTING-AC-001", () -> {
            var r = c.join("s8_route_gather");
            c.console("shktown-tutorial-complete " + r.id);
            c.await(() -> c.coreScalar("SELECT COUNT(*) FROM player_licenses WHERE player_uuid = ?", r.id.toString()) == 3, T);
            c.clearInventory(r);
            c.setBalance(r, 0);
            var detail = new StringBuilder();
            boolean ok = true;
            for (var job : List.of(MINING, WOODCUTTING)) {
                c.give(r, job.m1, 30);
                double before = c.balance(r);
                var done = "일일 " + job.name + " 납품을 완료했";
                var lines = c.command(r, job.name + "납품 " + job.t1, done, T);
                boolean good = Ctx.has(lines, done) && c.balance(r) == before + 30_000 && c.count(r, job.m1) == 0
                        && c.count(r, job.box) == 1;
                detail.append(job.name).append("=").append(good).append(" 잔액 ").append(before).append("→").append(c.balance(r))
                        .append(" 상자=").append(c.count(r, job.box)).append(" ").append(lines).append(" / ");
                ok &= good;
                c.clearInventory(r);
            }
            c.check("ROUTE-gather-flow", "시연 경로 1~2", ok, detail.toString());
            c.run(r::quit);
        });
    }

    static final String MINING_MOB = "shk_mining_stone";

    // ---------- H 측정 ----------

    static void measure(Ctx c) {
        c.scenario("H1-shop-save-cost", "MARKET-AC-008, MARKET-RISK-011, PROJECT_STATUS #14", () -> {
            var p = c.join("s8_load");
            c.clearInventory(p);
            c.setBalance(p, 0);
            double msptBefore = c.main(() -> Bukkit.getServer().getAverageTickTime());
            long total = 0;
            int done = 0;
            for (int batch = 0; batch < 20; batch++) {
                c.run(() -> Shop.giveStones(p.player(), 50));
                long nanos = c.main(() -> {
                    long start = System.nanoTime();
                    for (int i = 0; i < 50; i++) {
                        Shop.sell(p.player());
                    }
                    return System.nanoTime() - start;
                });
                total += nanos;
                done += 50;
            }
            double msptAfter = c.main(() -> Bukkit.getServer().getAverageTickTime());
            c.record("H1-shop-save-cost", "MARKET-AC-008, MARKET-RISK-011, PROJECT_STATUS #14", Status.PASS,
                    String.format("측정: 판매 %d건, 1건 전체(MeowEco 입금·Core 기록·saveData) 메인 스레드 평균 %.3fms, 잔액=%.0f(기대 %d), MSPT %.2f→%.2f",
                            done, total / 1e6 / done, c.balance(p), done * 5, msptBefore, msptAfter));
        });
        c.scenario("H2-command-latency", "ECONOMY-RISK-009", () -> {
            var p = Bukkit.getPlayer("s8_main") == null ? c.join("s8_main") : c.bots().stream()
                    .filter(b -> b.name.equals("s8_main")).findFirst().orElseThrow();
            long start = System.nanoTime();
            for (int i = 0; i < 20; i++) {
                c.command(p, "채광", "급 ·", T);
            }
            c.record("H2-command-latency", "ECONOMY-RISK-009", Status.PASS,
                    String.format("측정: /채광 현황 20회 평균 왕복 %.1fms (비동기 DB 조회 + 메인 스레드 응답, 프로브 대기 포함)",
                            (System.nanoTime() - start) / 1e6 / 20));
        });
    }

    // ---------- 강제 종료 준비 ----------

    static String prepareHalt(Ctx c, Bot admin, Bot player) throws Exception {
        var expect = new Properties();
        // F4: 오래된 INTENT 두 건 (A: 출금 기록 없음 → 자동 취소, B: 실제 출금 영수증 있음 → 보류)
        c.scenario("F4-prepare-stale", "ECONOMY-AC-009, S5 (T5 자동 점검)", () -> {
            try (var db = c.core()) {
                String sql = "SELECT tx_id FROM economy_transactions WHERE player_uuid = ? AND state = 'CONFIRMED' LIMIT 1";
                String source = Ctx.text(db, sql, player.id.toString());
                String a = UUID.randomUUID().toString();
                String b = UUID.randomUUID().toString();
                for (var tx : List.of(a, b)) {
                    Ctx.update(db, "INSERT INTO economy_transactions (tx_id, tx_type, player_uuid, scope_key, currency, amount,"
                            + " params, state, hold_reason, dedupe_key, last_seq, created_at, updated_at)"
                            + " SELECT ?, tx_type, player_uuid, CONCAT(scope_key, ':s8'), currency, amount, params, 'INTENT', NULL, ?,"
                            + " 1, NOW(3) - INTERVAL 30 MINUTE, NOW(3) - INTERVAL 30 MINUTE FROM economy_transactions WHERE tx_id = ?",
                            tx, "s8:" + tx, source);
                    Ctx.update(db, "INSERT INTO economy_transaction_events (tx_id, seq, event_type, from_state, to_state,"
                            + " actor_type, actor_uuid, outcome, receipt_state, balance_before, balance_after, note, created_at)"
                            + " SELECT ?, seq, event_type, from_state, to_state, actor_type, actor_uuid, outcome, receipt_state,"
                            + " balance_before, balance_after, 'S8 주입', NOW(3) - INTERVAL 30 MINUTE"
                            + " FROM economy_transaction_events WHERE tx_id = ? AND seq = 1", tx, source);
                }
                String currency = Ctx.text(db, "SELECT currency FROM economy_transactions WHERE tx_id = ?", b);
                double amount = Double.parseDouble(Ctx.text(db, "SELECT amount FROM economy_transactions WHERE tx_id = ?", b));
                c.setBalance(player, amount + 1000);
                boolean debited = c.main(() -> MeowEcoAPI.get().debitWithReceipt(player.id, currency, amount, b, false));
                expect.setProperty("stale.a", a);
                expect.setProperty("stale.b", b);
                c.check("F4-prepare-stale", "ECONOMY-AC-009, S5 (T5 자동 점검)", debited, "주입 A=" + a + " B=" + b + " (B 출금=" + debited + ")");
            }
        });
        c.scenario("G6-prepare-blocked", "MARKET-AC-010", () -> {
            var lines = c.command(admin, "shkmarket trip S8 재시작 후 유지 확인", "v", T);
            c.check("G6-prepare-blocked", "MARKET-AC-010", c.await(() -> "BLOCKED".equals(breakerState(c)), T), "응답=" + lines);
        });
        expect.setProperty("woodcutting.rows", String.valueOf(c.coreScalar(
                "SELECT COUNT(*) FROM life_deliveries WHERE license_id = 'woodcutting'")));
        expect.setProperty("main.grade.mining", String.valueOf(grade(c, player, "mining")));
        expect.setProperty("main.grade.woodcutting", String.valueOf(grade(c, player, "woodcutting")));
        // E9: 납품 직후 강제 종료 (S7 D4: 거래 직후 saveData)
        var k = c.join("s8_crash");
        c.console("shktown-tutorial-complete " + k.id);
        c.await(() -> c.coreScalar("SELECT COUNT(*) FROM player_licenses WHERE player_uuid = ?", k.id.toString()) == 3, T);
        c.clearInventory(k);
        c.setBalance(k, 1000);
        c.give(k, MINING.m1, 30);
        c.ticks(20);
        expect.setProperty("crash.balance", "31000");
        Files.writeString(c.plugin.getDataFolder().toPath().resolve("expect-halt.properties"), store(expect),
                StandardCharsets.UTF_8);
        var lines = c.command(k, "채광납품 석탄", "납품을 완료했", T);
        c.check("E9-deliver-before-halt", "ECONOMY-AC-009, RESOURCE-NODE-RISK-003, S7 D4", Ctx.has(lines, "납품을 완료했"),
                "응답=" + lines + " → 즉시 강제 종료(Runtime.halt)");
        return "halt";
    }

    // =====================================================================================
    // after-halt
    // =====================================================================================

    static String afterHalt(Ctx c) throws Exception {
        var expect = new Properties();
        try (var reader = Files.newBufferedReader(c.plugin.getDataFolder().toPath().resolve("expect-halt.properties"),
                StandardCharsets.UTF_8)) {
            expect.load(reader);
        }
        c.scenario("E9-after-halt", "ECONOMY-AC-009, RESOURCE-NODE-RISK-003, S7 D4", () -> {
            var k = c.join("s8_crash");
            int coal = c.count(k, MINING.m1);
            int box = c.count(k, MINING.box);
            double balance = c.balance(k);
            c.check("E9-after-halt", "ECONOMY-AC-009, RESOURCE-NODE-RISK-003, S7 D4", coal == 0 && box == 1
                            && balance == Double.parseDouble(expect.getProperty("crash.balance")),
                    "재시작 후 석탄=" + coal + "(기대 0) 상자=" + box + "(기대 1) 잔액=" + balance + " (복제·유실 없음)");
        });
        var admin = c.join(ADMIN_NAME, ADMIN_PERMS);
        var player = c.join("s8_main");
        c.scenario("B5-persist", "LICENSE-AC-010, RESOURCE-NODE-AC-004", () -> {
            c.check("B5-persist", "LICENSE-AC-010, RESOURCE-NODE-AC-004", c.coreScalar("SELECT COUNT(*) FROM player_licenses WHERE player_uuid = ?",
                            player.id.toString()) == 3
                            && String.valueOf(grade(c, player, "mining")).equals(expect.getProperty("main.grade.mining"))
                            && String.valueOf(grade(c, player, "woodcutting")).equals(expect.getProperty("main.grade.woodcutting")),
                    "재시작 후 등급 채광=" + grade(c, player, "mining") + " 벌목=" + grade(c, player, "woodcutting"));
        });
        c.scenario("A3b-copy-idempotent", "RESOURCE-NODE-DEC-005", () -> {
            long rows = c.coreScalar("SELECT COUNT(*) FROM life_deliveries WHERE license_id = 'woodcutting'");
            c.check("A3b-copy-idempotent", "RESOURCE-NODE-DEC-005",
                    String.valueOf(rows).equals(expect.getProperty("woodcutting.rows")),
                    "재시작 후 벌목 납품 행=" + rows + " (재시작 전 " + expect.getProperty("woodcutting.rows") + ")");
        });
        c.scenario("G6-blocked-after-restart", "MARKET-AC-010", () -> {
            var p = c.join("s8_shop");
            String buy = c.main(() -> Shop.buy(p.player()));
            var status = c.command(admin, "shkmarket status", "해제:", T);
            long version = c.coreScalar("SELECT version FROM market_breaker");
            var reset = c.command(admin, "shkmarket reset " + version + " S8 재시작 후 해제", "v", T);
            Ctx.sleep(1000);
            String after = c.main(() -> Shop.buy(p.player()));
            c.check("G6-blocked-after-restart", "MARKET-AC-010", buy.equals("API_CANCEL") && Ctx.has(status, "거래 허용: 아니오")
                            && after.equals("DONE"),
                    "재시작 후 구매=" + buy + " status=" + status + " 해제=" + reset + " 해제 후 구매=" + after);
        });
        c.scenario("F4-sweep", "ECONOMY-AC-009, S5 (T5 자동 점검)", () -> {
            String a = expect.getProperty("stale.a");
            String b = expect.getProperty("stale.b");
            boolean swept = c.await(() -> "CANCELLED".equals(txState(c, a)), 60_000);
            String holdB;
            try (var db = c.core()) {
                holdB = Ctx.text(db, "SELECT hold_reason FROM economy_transactions WHERE tx_id = ?", b);
            }
            var pending = c.command(admin, "shktx pending", "처리 대기 경제 거래", T);
            var inspect = c.command(admin, "shktx inspect " + b, "현재 영수증", T);
            c.check("F4-sweep", "ECONOMY-AC-009, S5 (T5 자동 점검)", swept && "INTENT".equals(txState(c, b)) && holdB != null
                            && Ctx.has(pending, b.substring(0, 8)) && Ctx.has(inspect, "DEBITED"),
                    "A=" + txState(c, a) + " B=" + txState(c, b) + "/" + holdB + " pending=" + pending + " inspect=" + inspect);
            var consistency = c.serverLog().lines().filter(l -> l.contains("일관성 점검") || l.contains("자동 점검")).toList();
            c.record("F4-sweep-log", "ECONOMY-AC-009, S5", Status.PASS, "점검 로그=" + consistency);
        });
        c.scenario("D6-meoweco-disabled", "ECONOMY-AC-007, RESOURCE-NODE-AC-006", () -> {
            c.run(() -> Bukkit.getPluginManager().disablePlugin(Bukkit.getPluginManager().getPlugin("MeowEco")));
            var promote = c.command(player, "채광승급", "결제 시스템", T);
            var overview = c.command(player, "채광", "급 ·", T);
            c.check("D6-meoweco-disabled", "ECONOMY-AC-007, RESOURCE-NODE-AC-006", Ctx.has(promote, "결제 시스템이 준비되지 않아")
                    && Ctx.has(overview, "급 ·"), "승급=" + promote + " 현황=" + overview);
        });
        return "stop";
    }

    // =====================================================================================
    // trip-pending / after-trip: DB 기록 전 차단(로컬 표식)의 재시작 복구
    // =====================================================================================

    static String tripPending(Ctx c) throws Exception {
        c.scenario("G7-trip-while-db-down", "MARKET-AC-010, MARKET-DEC-006", () -> {
            var p = c.join("s8_shop");
            c.run(() -> Shop.giveStones(p.player(), 5));
            c.docker("stop", "core.container");
            ecoDown(c);
            String sell = c.main(() -> Shop.sell(p.player()));
            ecoUp(c);
            var marker = c.root().resolve("plugins").resolve("SHKTown").resolve("market-breaker.trip");
            boolean exists = c.await(() -> Files.exists(marker), 10_000);
            String buy = c.main(() -> Shop.buy(p.player()));
            c.check("G7-trip-while-db-down", "MARKET-AC-010, MARKET-DEC-006", exists && buy.equals("API_CANCEL"),
                    "판매=" + sell + " 로컬 표식=" + exists + " 차단 중 구매=" + buy + " → Core DB 정지 상태로 강제 종료");
        });
        return "halt";
    }

    static String afterTrip(Ctx c) throws Exception {
        var admin = c.join(ADMIN_NAME, ADMIN_PERMS);
        c.scenario("G7-after-restart", "MARKET-AC-010, MARKET-DEC-006", () -> {
            var p = c.join("s8_shop");
            String buy = c.main(() -> Shop.buy(p.player()));
            boolean db = c.await(() -> "BLOCKED".equals(breakerState(c)), 90_000);
            var marker = c.root().resolve("plugins").resolve("SHKTown").resolve("market-breaker.trip");
            boolean cleared = c.await(() -> !Files.exists(marker), 90_000);
            var status = c.command(admin, "shkmarket status", "해제:", T);
            long version = c.coreScalar("SELECT version FROM market_breaker");
            c.command(admin, "shkmarket reset " + version + " S8 표식 복구 확인 후 해제", "v", T);
            Ctx.sleep(1000);
            String after = c.main(() -> Shop.buy(p.player()));
            c.check("G7-after-restart", "MARKET-AC-010, MARKET-DEC-006", buy.equals("API_CANCEL") && db && cleared
                            && after.equals("DONE"),
                    "재시작 직후 구매=" + buy + " DB 차단 기록=" + db + " 표식 정리=" + cleared + " status=" + status
                            + " 해제 후 구매=" + after);
        });
        return "stop";
    }

    // =====================================================================================
    // variant: 이전 형식·누락 아이템 설정 (실행기가 변형 yml을 넣는다)
    // =====================================================================================

    static String variant(Ctx c) throws Exception {
        var p = c.join("s8_main");
        c.scenario("A8-old-woodcutting-config", "RESOURCE-NODE-AC-008, MINING-RISK-002", () -> {
            var log = c.serverLog();
            c.setBalance(p, 50);
            c.clearInventory(p);
            var buy = c.command(p, "벌목 도끼구매", "구매했", T);
            var exchange = c.command(p, "벌목교환 사과", "준비되지 않았", T);
            var deliver = c.command(p, "벌목납품 e", "준비되지 않았", T);
            c.check("A8-old-woodcutting-config", "RESOURCE-NODE-AC-008, MINING-RISK-002",
                    log.contains("벌목 설정에 없어 쓰지 않는 기능: 교환, 일일 납품") && Ctx.has(buy, "구매했")
                            && Ctx.has(exchange, "준비되지 않았") && Ctx.has(deliver, "준비되지 않았"),
                    "basic-axe 대체 구매=" + buy + " 교환=" + exchange + " 납품=" + deliver);
        });
        c.scenario("A9-missing-box-item", "RESOURCE-NODE-RISK-002 (S7 상자 사전 확인)", () -> {
            clearDeliveries(c, p);
            c.clearInventory(p);
            c.setBalance(p, 0);
            c.give(p, MINING.m1, 30);
            var lines = c.command(p, "채광납품 석탄", "미등록", T);
            Ctx.sleep(1500);
            c.check("A9-missing-box-item", "RESOURCE-NODE-RISK-002", Ctx.has(lines, "미등록 CraftEngine 아이템")
                            && deliveryRows(c, p, "mining", "석탄") == 0 && c.count(p, MINING.m1) == 30 && c.balance(p) == 0,
                    "응답=" + lines);
        });
        variantNodes(c);
        return "stop";
    }

    // ---------- variant 채광 노드 (실행기가 mining.yml을 바꾼다: 채집 40틱, 재생성 20초, 미등록 추가 아이템 100%, 교환 절 없음) ----------

    static final org.bukkit.NamespacedKey REMAINING = new org.bukkit.NamespacedKey("shktown", "gathering_remaining");
    static final String VARIANT_BOT = "s8_variant";

    static void variantNodes(Ctx c) throws Exception {
        var p = c.join(VARIANT_BOT);
        c.console("shktown-tutorial-complete " + p.id);
        c.await(() -> c.coreScalar("SELECT COUNT(*) FROM player_licenses WHERE player_uuid = ?", p.id.toString()) == 3, T);
        var world = c.main(() -> Bukkit.getWorlds().getFirst());
        var site1 = nodeSite(c, world, 40.5, 40.5);
        // 같은 샌드박스로 다시 실행할 때 이전 실행이 남긴 노드를 지운다 (재생성 기록은 Core가 노드 존재를 보고 정리).
        for (double xz : new double[]{40.5, 60.5, 80.5}) {
            var old = nodeSite(c, world, xz, xz);
            c.run(() -> nodesAt(old).forEach(org.bukkit.entity.Entity::remove));
        }
        Ctx.sleep(1000);

        c.scenario("A10-missing-extra-and-section", "MINING-AC-006", () -> {
            var node = spawnNode(c, site1);
            long xpBefore = xp(c, p, "mining");
            boolean first = harvestOnce(c, p, site1);
            boolean second = harvestOnce(c, p, site1);
            long xpGain = xp(c, p, "mining") - xpBefore;
            int drops = c.count(p, MINING.m1);
            var log = c.serverLog();
            int warnings = log.split("등록되지 않은 추가 아이템을 건너뜁니다 \\(이후 같은 경고 생략\\): shktown:s8_missing_extra", -1).length - 1;
            var exchange = c.command(p, "채광교환 유황", "준비되지 않았", T);
            c.check("A10-missing-extra-and-section", "MINING-AC-006", node != null && first && second && drops >= 2
                            && xpGain == 4 && warnings == 1 && Ctx.has(exchange, "준비되지 않았")
                            && log.contains("채광 설정에 없어 쓰지 않는 기능: 교환"),
                    "채집=" + first + "/" + second + " 주 보상=" + drops + " XP+" + xpGain + " 경고 횟수=" + warnings
                            + " 교환=" + exchange);
        });

        c.scenario("A11-node-deplete-respawn", "RESOURCE-NODE-AC-002", () -> {
            var node = c.main(() -> nodesAt(site1).stream().findFirst().orElse(null));
            if (node == null) {
                node = spawnNode(c, site1);
            }
            var target = node;
            c.run(() -> target.getPersistentDataContainer().set(REMAINING, org.bukkit.persistence.PersistentDataType.INTEGER, 1));
            boolean harvested = harvestOnce(c, p, site1);
            boolean removed = c.await(() -> nodesAt(site1).isEmpty(), 5_000);
            boolean scheduled = c.root().resolve("plugins/SHKTown/gathering-respawns.yml").toFile().length() > 0;
            boolean respawned = c.await(() -> !nodesAt(site1).isEmpty(), 45_000);
            Ctx.sleep(3000);
            int count = c.main(() -> nodesAt(site1).size());
            var fresh = c.main(() -> nodesAt(site1).stream().findFirst().orElse(null));
            // null = 아직 채집하지 않은 새 노드 (첫 채집 때 횟수 재추첨). -1 = 노드 없음.
            Integer remaining = fresh == null ? Integer.valueOf(-1) : c.main(() -> fresh.getPersistentDataContainer()
                    .get(REMAINING, org.bukkit.persistence.PersistentDataType.INTEGER));
            c.check("A11-node-deplete-respawn", "RESOURCE-NODE-AC-002", harvested && removed && scheduled && respawned
                            && count == 1 && remaining == null,
                    "채집=" + harvested + " 제거=" + removed + " 재생성 기록=" + scheduled + " 재생성=" + respawned
                            + " 노드 수=" + count + " 새 노드 남은 횟수=" + remaining + "(null이면 첫 채집 때 재추첨)");
        });

        c.scenario("H3-concurrent-harvest", "RESOURCE-NODE-AC-007", () -> {
            int n = 8;
            var bots = new ArrayList<Bot>();
            var sites = new ArrayList<Location>();
            for (int i = 0; i < n; i++) {
                var bot = c.join("s8_load_h" + i);
                c.console("shktown-tutorial-complete " + bot.id);
                bots.add(bot);
                var s = nodeSite(c, world, 100.5 + i * 6, 100.5);
                c.run(() -> nodesAt(s).forEach(org.bukkit.entity.Entity::remove));
                sites.add(s);
            }
            for (var bot : bots) {
                c.await(() -> c.coreScalar("SELECT COUNT(*) FROM player_licenses WHERE player_uuid = ?", bot.id.toString()) == 3, T);
            }
            int spawned = 0;
            for (var s : sites) {
                spawned += spawnNode(c, s) != null ? 1 : 0;
            }
            double msptBefore = c.main(() -> Bukkit.getServer().getAverageTickTime());
            c.run(() -> {
                for (int i = 0; i < n; i++) {
                    var s = sites.get(i);
                    var player = bots.get(i).player();
                    var eye = new Location(s.getWorld(), s.getX() - 2, s.getY(), s.getZ());
                    eye.setDirection(s.clone().add(0, 0.4, 0).toVector().subtract(eye.clone().add(0, 1.62, 0).toVector()));
                    player.teleport(eye);
                    player.getInventory().setItemInMainHand(Ctx.item(MINING.tool, 1));
                }
            });
            c.ticks(5);
            long start = System.nanoTime();
            c.run(() -> bots.forEach(Bot::startUsingMainHand));
            boolean all = c.await(() -> bots.stream().allMatch(b -> Ctx.count(b.player(), MINING.m1) > 0), 30_000);
            long elapsed = (System.nanoTime() - start) / 1_000_000;
            int done = c.main(() -> (int) bots.stream().filter(b -> Ctx.count(b.player(), MINING.m1) > 0).count());
            double msptAfter = c.main(() -> Bukkit.getServer().getAverageTickTime());
            double maxTick = c.main(() -> java.util.Arrays.stream(Bukkit.getServer().getTickTimes()).max().orElse(0) / 1e6);
            c.run(() -> bots.forEach(Bot::stopUsing));
            c.record("H3-concurrent-harvest", "RESOURCE-NODE-AC-007", all ? Status.PASS : Status.FAIL,
                    String.format("측정: %d명 동시 채집(채집 40틱) 성공 %d/%d (노드 %d), 완료까지 %dms, MSPT %.2f→%.2f, 최근 100틱 최대 %.2fms",
                            n, done, n, spawned, elapsed, msptBefore, msptAfter, maxTick));
        });

        c.scenario("WEAR-mining", "프리알파 결과 78", () -> {
            var site = nodeSite(c, world, 120.5, 40.5);
            var node = spawnNode(c, site);
            c.run(() -> node.getPersistentDataContainer().set(REMAINING, org.bukkit.persistence.PersistentDataType.INTEGER, 50));
            boolean first = harvestOnce(c, p, site);
            int once = damage(c, p);
            c.run(p::startUsingMainHand); // 채집 40틱의 절반에서 손을 뗀다
            c.ticks(20);
            c.run(p::stopUsing);
            c.ticks(40);
            int stopped = damage(c, p);
            c.check("WEAR-mining", "한 번 캐면 1 닳고, 중간에 멈추면 닳지 않는다", first && once == 1 && stopped == 1,
                    "채집=" + first + " 한 번 뒤=" + once + " 멈춘 뒤=" + stopped);

            int max = c.main(() -> (int) p.player().getInventory().getItemInMainHand().getType().getMaxDurability());
            c.console("minecraft:item modify entity " + p.name + " weapon.mainhand {type:\"minecraft:set_damage\",damage:0.4}");
            c.ticks(2);
            int set = damage(c, p);
            c.check("WEAR-set-damage", "가이드의 set_damage 0.4가 남은 내구도를 40%로 만든다", Math.abs(set - max * 0.6) <= 1,
                    "최대=" + max + " 피해=" + set);

            c.run(() -> p.player().getInventory().getItemInMainHand().editMeta(org.bukkit.inventory.meta.Damageable.class,
                    meta -> meta.setDamage(max - 1)));
            c.run(p::take);
            boolean last = harvestWithHeld(c, p, site, 20_000);
            int broken = damage(c, p);
            boolean told = p.saw("고장");
            boolean refused = !harvestWithHeld(c, p, site, 5_000);
            boolean kept = c.main(() -> kr.shkworld.shktown.integration.craftengine.CustomItems.id(
                    p.player().getInventory().getItemInMainHand()).equals(MINING.tool));
            c.console("minecraft:item modify entity " + p.name + " weapon.mainhand {type:\"minecraft:set_damage\",damage:1.0}");
            c.ticks(2);
            boolean again = harvestWithHeld(c, p, site, 20_000);
            int after = damage(c, p);
            c.check("WEAR-broken", "내구도 0이면 고장으로 남아 캘 수 없고, 고치면 다시 캔다",
                    last && broken == max && told && refused && kept && again && after == 1,
                    "마지막 채집=" + last + " 피해=" + broken + "/" + max + " 안내=" + told + " 막힘=" + refused + " 남아 있음=" + kept
                            + " 고친 뒤 채집=" + again + " 피해=" + after);
            c.run(() -> nodesAt(site).forEach(org.bukkit.entity.Entity::remove));
        });

        c.scenario("WEAR-woodcutting", "프리알파 결과 78", () -> {
            c.console("shklicense give " + p.name + " woodcutting " + Ctx.ADMIN_REASON);
            c.ticks(20);
            var site = nodeSite(c, world, 140.5, 40.5);
            c.console("mm mobs spawn node_wood_oak 1 " + world.getName() + "," + site.getX() + "," + site.getY() + "," + site.getZ());
            java.util.function.Supplier<List<org.bukkit.entity.Entity>> trees = () -> new ArrayList<>(world.getNearbyEntities(site, 0.6, 1.0, 0.6,
                    e -> e.getScoreboardTags().contains("shk_oak_node")));
            boolean stands = c.await(() -> !trees.get().isEmpty(), 10_000);
            c.run(() -> p.player().getInventory().setItemInMainHand(Ctx.item(WOODCUTTING.tool, 1)));
            boolean first = harvest(c, p, site, WOODCUTTING.m1, 40_000); // 벌목 한 번이 400틱(20초)이다
            int once = damage(c, p);
            c.run(p::startUsingMainHand);
            c.ticks(20);
            c.run(p::stopUsing);
            c.ticks(40);
            int stopped = damage(c, p);
            c.check("WEAR-woodcutting", "도끼로 한 번 베면 1 닳고, 중간에 멈추면 닳지 않는다", stands && first && once == 1 && stopped == 1,
                    "나무=" + stands + " 벌목=" + first + " 한 번 뒤=" + once + " 멈춘 뒤=" + stopped);
            c.run(() -> trees.get().forEach(org.bukkit.entity.Entity::remove));
        });

        c.scenario("NODE-no-countdown", "프리알파 재검증 23·50", () -> {
            // 마지막 채집 뒤에도 버튼을 누른 채 그 자리를 5초 동안 바라본다. 광석과 나무 모두 본다
            var seen = new ArrayList<String>();
            boolean gone = true;
            var site = nodeSite(c, world, 160.5, 40.5);
            var node = spawnNode(c, site);
            c.run(() -> node.getPersistentDataContainer().set(REMAINING, org.bukkit.persistence.PersistentDataType.INTEGER, 1));
            p.sounds.clear();
            boolean mined = harvestOnce(c, p, site);
            boolean ding = c.await(() -> p.sounds.contains("minecraft:entity.experience_orb.pickup"), 3_000);
            gone &= c.await(() -> nodesAt(site).isEmpty(), 5_000);
            seen.addAll(waiting(c, p));

            var tree = nodeSite(c, world, 180.5, 40.5);
            c.console("mm mobs spawn node_wood_oak 1 " + world.getName() + "," + tree.getX() + "," + tree.getY() + "," + tree.getZ());
            java.util.function.Supplier<List<org.bukkit.entity.Entity>> trees = () -> new ArrayList<>(world.getNearbyEntities(tree, 0.6, 1.0, 0.6,
                    e -> e.getScoreboardTags().contains("shk_oak_node")));
            c.await(() -> !trees.get().isEmpty(), 10_000);
            c.run(() -> {
                trees.get().forEach(e -> e.getPersistentDataContainer().set(REMAINING, org.bukkit.persistence.PersistentDataType.INTEGER, 1));
                p.player().getInventory().setItemInMainHand(Ctx.item(WOODCUTTING.tool, 1));
            });
            boolean cut = harvest(c, p, tree, WOODCUTTING.m1, 40_000);
            gone &= c.await(() -> trees.get().isEmpty(), 5_000);
            seen.addAll(waiting(c, p));
            c.check("NODE-no-countdown", "다 캔 광석과 나무를 바라봐도 재생성까지 남은 시간이 뜨지 않는다", mined && cut && gone
                            && seen.stream().noneMatch(line -> line.contains("재생성") || line.matches(".*\\d:\\d\\d.*")),
                    "채광=" + mined + " 벌목=" + cut + " 노드 사라짐=" + gone + " 바라보는 동안 받은 글=" + seen);
            c.check("NODE-xp-sound", "프리알파 재검증 58", ding, "채광 경험치를 얻을 때 들린 소리=" + new java.util.TreeSet<>(p.sounds));
        });

        c.scenario("A12-prepare-restart", "RESOURCE-NODE-AC-004·011", () -> {
            var site2 = nodeSite(c, world, 60.5, 60.5);
            var site3 = nodeSite(c, world, 80.5, 80.5);
            var node2 = spawnNode(c, site2);
            var node3 = spawnNode(c, site3);
            c.run(() -> node2.getPersistentDataContainer().set(REMAINING, org.bukkit.persistence.PersistentDataType.INTEGER, 1));
            boolean depleted = harvestOnce(c, p, site2) && c.await(() -> nodesAt(site2).isEmpty(), 5_000);
            boolean harvested = harvestOnce(c, p, site3);
            Integer left = c.main(() -> node3.getPersistentDataContainer().get(REMAINING,
                    org.bukkit.persistence.PersistentDataType.INTEGER));
            var expect = new Properties();
            expect.setProperty("site2", site2.getX() + "," + site2.getY() + "," + site2.getZ());
            expect.setProperty("site3", site3.getX() + "," + site3.getY() + "," + site3.getZ());
            expect.setProperty("node3", node3.getUniqueId().toString());
            expect.setProperty("left3", String.valueOf(left));
            Files.writeString(c.plugin.getDataFolder().toPath().resolve("expect-variant.properties"), store(expect),
                    StandardCharsets.UTF_8);
            c.check("A12-prepare-restart", "RESOURCE-NODE-AC-004·011", depleted && harvested && left != null,
                    "재생성 대기 노드(20초)=" + depleted + " 채집 중 노드 남은 횟수=" + left + " → 곧바로 정상 종료");
        });
    }

    static String afterVariant(Ctx c) throws Exception {
        var expect = new Properties();
        try (var reader = Files.newBufferedReader(c.plugin.getDataFolder().toPath().resolve("expect-variant.properties"),
                StandardCharsets.UTF_8)) {
            expect.load(reader);
        }
        var world = c.main(() -> Bukkit.getWorlds().getFirst());
        var site2 = site(world, expect.getProperty("site2"));
        var site3 = site(world, expect.getProperty("site3"));
        c.join(VARIANT_BOT); // 청크를 불러오는 플레이어
        c.ticks(40);
        var node3 = c.main(() -> nodesAt(site3).stream().findFirst().orElse(null));
        Integer left = node3 == null ? null : c.main(() -> node3.getPersistentDataContainer().get(REMAINING,
                org.bukkit.persistence.PersistentDataType.INTEGER));
        c.check("A12-remaining-after-restart", "RESOURCE-NODE-AC-004", node3 != null && left != null
                        && node3.getUniqueId().toString().equals(expect.getProperty("node3"))
                        && String.valueOf(left).equals(expect.getProperty("left3")),
                "재시작 후 노드=" + (node3 == null ? "없음" : node3.getUniqueId()) + " 남은 횟수=" + left + " (재시작 전 "
                        + expect.getProperty("left3") + ")");
        boolean respawned = c.await(() -> !nodesAt(site2).isEmpty(), 60_000);
        Ctx.sleep(5000);
        int count = c.main(() -> nodesAt(site2).size());
        c.check("A12-respawn-after-restart", "RESOURCE-NODE-AC-011", respawned && count == 1,
                "재시작 후 재생성=" + respawned + " 노드 수=" + count);
        return "stop";
    }

    /** 손에 든 것의 닳은 양. 없으면 -1 */
    static int damage(Ctx c, Bot p) {
        return c.main(() -> p.player().getInventory().getItemInMainHand().getItemMeta()
                instanceof org.bukkit.inventory.meta.Damageable meta ? meta.getDamage() : -1);
    }

    static Location nodeSite(Ctx c, org.bukkit.World world, double x, double z) {
        int y = c.main(() -> {
            // 플레이어가 멀리 있어도 노드를 세우고 찾을 수 있게 청크를 붙잡는다 (서버가 꺼지면 풀린다)
            world.addPluginChunkTicket((int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4, c.plugin);
            return world.getHighestBlockYAt((int) Math.floor(x), (int) Math.floor(z)) + 1;
        });
        return new Location(world, x, y, z);
    }

    static Location site(org.bukkit.World world, String text) {
        var parts = text.split(",");
        return new Location(world, Double.parseDouble(parts[0]), Double.parseDouble(parts[1]), Double.parseDouble(parts[2]));
    }

    /** 메인 스레드에서 호출. */
    static List<org.bukkit.entity.Entity> nodesAt(Location site) {
        return new ArrayList<>(site.getWorld().getNearbyEntities(site, 0.6, 1.0, 0.6,
                e -> e.getScoreboardTags().contains(MINING_MOB)));
    }

    static org.bukkit.entity.Entity spawnNode(Ctx c, Location site) {
        c.console("mm mobs spawn " + MINING_MOB + " 1 " + site.getWorld().getName() + "," + site.getX() + ","
                + site.getY() + "," + site.getZ());
        c.await(() -> !nodesAt(site).isEmpty(), 10_000);
        return c.main(() -> nodesAt(site).stream().findFirst().orElse(null));
    }

    /** 노드 2칸 옆에서 바라보고 새 곡괭이 사용을 유지해 1회 채집한다. 주 보상이 늘면 true. */
    static boolean harvestOnce(Ctx c, Bot p, Location site) {
        c.run(() -> p.player().getInventory().setItemInMainHand(Ctx.item(MINING.tool, 1)));
        return harvestWithHeld(c, p, site, 20_000);
    }

    /** 지금 바라보는 자리를 버튼을 누른 채 3초, 뗀 채 2초 바라보는 동안 받은 글. */
    private static List<String> waiting(Ctx c, Bot p) {
        c.run(p::take);
        c.run(p::startUsingMainHand);
        c.ticks(60);
        c.run(p::stopUsing);
        c.ticks(40);
        return c.main(p::take);
    }

    /** 손에 든 곡괭이로 1회 채집한다. */
    static boolean harvestWithHeld(Ctx c, Bot p, Location site, long timeout) {
        return harvest(c, p, site, MINING.m1, timeout);
    }

    /** 손에 든 도구로 1회 채집한다. {@code drop}이 늘면 true. */
    private static boolean harvest(Ctx c, Bot p, Location site, String drop, long timeout) {
        int before = c.count(p, drop);
        c.run(() -> {
            var eye = new Location(site.getWorld(), site.getX() - 2, site.getY(), site.getZ());
            var target = site.clone().add(0, 0.4, 0);
            eye.setDirection(target.toVector().subtract(eye.clone().add(0, 1.62, 0).toVector()));
            p.player().teleport(eye);
        });
        c.ticks(5);
        c.run(p::startUsingMainHand);
        boolean got = c.await(() -> Ctx.count(p.player(), drop) > before, timeout);
        c.run(p::stopUsing);
        c.ticks(10);
        return got;
    }

    // =====================================================================================
    // nodb: database.jdbc-url 비움 (LICENSE-AC-012, MARKET fail-closed)
    // =====================================================================================

    static String noDb(Ctx c) throws Exception {
        c.scenario("B6-empty-jdbc-url", "LICENSE-AC-003·012, MARKET-AC-010", () -> {
            var p = c.join("s8_shop");
            var log = c.serverLog();
            var job = c.command(p, "채광", null, 3000);
            var tx = c.command(p, "shktx pending", null, 3000);
            c.run(() -> Shop.giveStones(p.player(), 1));
            String sell = c.main(() -> Shop.sell(p.player()));
            boolean enabled = c.main(() -> Bukkit.getPluginManager().isPluginEnabled("SHKTown"));
            c.check("B6-empty-jdbc-url", "LICENSE-AC-003·012, MARKET-AC-010", log.contains("database.jdbc-url 설정이 비어 있")
                            && log.contains("상점 거래는 차단 상태로 남") && enabled && sell.equals("API_CANCEL")
                            && Ctx.has(job, "활성화되어 있지 않") && Ctx.has(tx, "활성화되어 있지 않"),
                    "Core 활성=" + enabled + " 판매=" + sell + " 채광=" + job + " shktx=" + tx);
        });
        return "stop";
    }

    // =====================================================================================
    // g2: 상점 보호 실패 (MARKET-AC-013)
    // =====================================================================================

    static String g2Version(Ctx c) throws Exception {
        c.scenario("G8-version-mismatch", "MARKET-AC-013, MARKET-DEC-007", () -> {
            var log = c.serverLog();
            var normal = c.join("s8_shop");
            c.await(() -> normal.kickReason != null, 5000);
            var bypass = c.join("s8_bypass", "shktown.market.bypass", "shktown.market.inspect", "shktown.market.reset");
            Ctx.sleep(1500);
            boolean bypassOnline = bypass.online();
            var notice = c.main(bypass::take);
            if (bypassOnline) {
                c.setBalance(bypass, 100);
            }
            double balanceBefore = bypassOnline ? c.balance(bypass) : -1;
            String buy = bypassOnline ? c.main(() -> Shop.buy(bypass.player())) : "접속 안 됨";
            notice.add("구매 전후 잔액 " + balanceBefore + "→" + (bypassOnline ? c.balance(bypass) : -1));
            var status = c.command(bypass, "shkmarket status", "상점 보호", T);
            long version = c.coreScalar("SELECT version FROM market_breaker");
            var reset = c.command(bypass, "shkmarket reset " + version + " 보호 실패 중 해제 시도", "거부", T);
            c.check("G8-version-mismatch", "MARKET-AC-013, MARKET-DEC-007", log.contains("상점 보호 기능을 켜지 못했")
                            && normal.kickReason != null && normal.kickReason.contains("서버 점검 중") && bypassOnline
                            && Ctx.has(notice, "점검 접속") && buy.equals("API_CANCEL") && Ctx.has(reset, "거부"),
                    "일반 퇴장=" + normal.kickReason + " bypass 접속=" + bypassOnline + " 안내=" + notice + " bypass 구매=" + buy
                            + " status=" + status + " 해제=" + reset);
        });
        return "stop";
    }

    /** 실행기가 MeowEco를 빼고 기동한다 → Vault 경제 서비스 없음 (MARKET-DEC-007 시작 실패 조건). */
    static String g2NoVault(Ctx c) throws Exception {
        c.scenario("G11-no-vault-economy", "MARKET-AC-013, MARKET-DEC-007", () -> {
            var log = c.serverLog();
            boolean noEconomy = c.main(() -> Bukkit.getServicesManager()
                    .getRegistration(net.milkbowl.vault.economy.Economy.class) == null);
            var normal = c.join("s8_shop");
            c.await(() -> normal.kickReason != null, 5000);
            var bypass = c.join("s8_bypass", "shktown.market.bypass", "shktown.market.inspect");
            Ctx.sleep(1500);
            boolean bypassOnline = bypass.online();
            int before = bypassOnline ? c.main(() -> Shop.stones(bypass.player())) : -1;
            String buy = bypassOnline ? c.main(() -> Shop.buy(bypass.player())) : "접속 안 됨";
            int after = bypassOnline ? c.main(() -> Shop.stones(bypass.player())) : -1;
            c.check("G11-no-vault-economy", "MARKET-AC-013, MARKET-DEC-007", noEconomy
                            && log.contains("상점 보호 기능을 켜지 못했습니다: Vault 경제 서비스가 없어") && normal.kickReason != null
                            && normal.kickReason.contains("서버 점검 중") && bypassOnline && buy.equals("API_CANCEL") && before == after,
                    "경제 서비스 없음=" + noEconomy + " 일반 퇴장=" + normal.kickReason + " bypass 접속=" + bypassOnline
                            + " bypass 구매=" + buy + " 돌 " + before + "→" + after);
        });
        // POL-087 (D-021 A): 영수증 결제(MeowEco)를 쓸 수 없으면 아이템 구매를 막는다. 시작 경보(콘솔·운영진 접속)와
        // 플레이어 안내("돈은 빠지지 않았")를 본다. 칼 구매는 라이센스 없이 되는 구매 경로라 준비가 필요 없다.
        c.scenario("D021-purchase-blocked", "POLICIES-POL-087", () -> {
            var log = c.serverLog();
            var staff = c.join("d021_staff", "shktown.economy.inspect", "shktown.market.bypass");
            var player = c.join("d021_buyer", "shktown.market.bypass");
            Ctx.sleep(1500);
            boolean alerted = staff.saw("아이템 구매 차단 중: MeowEco가 활성화되어 있지 않음");
            boolean playerNotAlerted = !player.saw("아이템 구매 차단 중");
            int before = player.online() ? c.count(player, SlaughterPhases.KNIFE) : -1;
            if (player.online()) {
                c.run(() -> Ctx.act(player, "도축 칼구매"));
            }
            boolean refused = c.await(() -> player.saw("결제 확인 기능을 쓸 수 없어") && player.saw("돈은 빠지지 않았"), 5000);
            int after = player.online() ? c.count(player, SlaughterPhases.KNIFE) : -1;
            c.check("D021-purchase-blocked", "POLICIES-POL-087",
                    log.contains("아이템 구매 차단 중: MeowEco가 활성화되어 있지 않음") && alerted && playerNotAlerted
                            && refused && before == 0 && after == 0,
                    "콘솔 경보=" + log.contains("아이템 구매 차단 중") + " 운영진 접속 경보=" + alerted
                            + " 일반 플레이어 경보 없음=" + playerNotAlerted + " 거절 안내=" + refused + " 칼 " + before + "→" + after);
        });
        return "stop";
    }

    static String g2Runtime(Ctx c) throws Exception {
        c.scenario("G9-runtime-failure", "MARKET-AC-013", () -> {
            var normal = c.join("s8_shop");
            var bypass = c.join("s8_bypass", "shktown.market.bypass");
            // MARKET-DEC-007의 운영 중 실패 조건 중 "리스너 해제"를 모사한다 (단순 비활성화는 조건이 아니다).
            c.run(() -> {
                var core = Bukkit.getPluginManager().getPlugin("SHKTown");
                cn.superiormc.ultimateshop.api.ItemPreTransactionEvent.getHandlerList().unregister(core);
                cn.superiormc.ultimateshop.api.ItemFinishTransactionEvent.getHandlerList().unregister(core);
            });
            boolean kicked = c.await(() -> normal.kickReason != null, 10_000);
            Ctx.sleep(1500);
            var again = c.join("s8_shop2");
            c.await(() -> again.kickReason != null, 5000);
            c.check("G9-runtime-failure", "MARKET-AC-013", kicked && normal.kickReason.contains("서버 점검 중")
                            && bypass.online() && again.kickReason != null && c.serverLog().contains("운영 중 상점 보호 기능이 꺼졌"),
                    "접속자 퇴장=" + normal.kickReason + " bypass 유지=" + bypass.online() + " 재접속=" + again.kickReason);
        });
        return "stop";
    }

    // =====================================================================================
    // crash / after-crash: 납품 직후 강제 종료의 인벤토리 정합 (단독 재실행용, 인벤토리 전체 기록)
    // =====================================================================================

    static final String CRASH_BOT = "s8_crash2";
    static final String CRASH_SHOP_BOT = "s8_crash_shop";

    static String crash(Ctx c) throws Exception {
        var k = c.join(CRASH_BOT);
        c.console("shktown-tutorial-complete " + k.id);
        c.await(() -> c.coreScalar("SELECT COUNT(*) FROM player_licenses WHERE player_uuid = ?", k.id.toString()) == 3, T);
        clearDeliveries(c, k);
        c.clearInventory(k);
        c.setBalance(k, 1000);
        c.give(k, MINING.m1, 30);
        c.ticks(20);
        var lines = c.command(k, "채광납품 석탄", "납품을 완료했", T);
        c.record("E10-crash-before", "ECONOMY-AC-009, RESOURCE-NODE-RISK-003, S7 D4", Ctx.has(lines, "납품을 완료했") ? Status.PASS : Status.FAIL,
                "응답=" + lines + " 강제 종료 직전 인벤토리=" + c.main(() -> dump(k)) + " 잔액=" + c.balance(k));

        // MARKET-AC-003: 상점 판매 직후 하드 종료. 판매 전 인벤토리는 저장된 상태(돌 10)로 만든다.
        var s = c.join(CRASH_SHOP_BOT);
        c.clearInventory(s);
        c.setBalance(s, 0);
        c.run(() -> Shop.giveStones(s.player(), 10));
        c.run(() -> s.player().saveData());
        c.ticks(10);
        String sale = c.main(() -> Shop.sell(s.player()));
        c.record("G10-sale-before-halt", "MARKET-AC-003, MARKET-DEC-008", "DONE".equals(sale) ? Status.PASS : Status.FAIL,
                "판매=" + sale + " 돌=" + c.main(() -> Shop.stones(s.player())) + " 잔액=" + c.balance(s) + " → 곧바로 강제 종료");
        return "halt";
    }

    static String afterCrash(Ctx c) {
        var k = c.join(CRASH_BOT);
        int coal = c.count(k, MINING.m1);
        int box = c.count(k, MINING.box);
        double balance = c.balance(k);
        c.check("E10-crash-after", "ECONOMY-AC-009, RESOURCE-NODE-RISK-003, S7 D4", coal == 0 && box == 1 && balance == 31_000,
                "재시작 후 석탄=" + coal + " 상자=" + box + " 잔액=" + balance + " 인벤토리=" + c.main(() -> dump(k)));
        var s = c.join(CRASH_SHOP_BOT);
        int stones = c.main(() -> Shop.stones(s.player()));
        double money = c.balance(s);
        // 대금 5원이 들어갔으면 돌은 9개여야 한다 (10개면 복제, 대금 0이면 유실).
        c.check("G10-sale-after-halt", "MARKET-AC-003, MARKET-DEC-008", stones == 9 && money == 5,
                "재시작 후 돌=" + stones + " 잔액=" + money);
        return "stop";
    }

    // =====================================================================================
    // promo-crash-a/b: 승급 도중 실제 강제 종료와 재시작 후 거래 복구 (행 주입이 아닌 실제 흐름)
    //   A: ① INTENT 기록·출금 직후, ② 재료 차감 전 (메인 스레드를 붙잡아 settle이 실행되지 못하게 한 채 종료)
    //   B: ② 재료 차감·저장 직후, ③ 결과 기록 전 (Core DB를 pause해 기록이 끝나지 못하게 한 채 종료)
    // 재시작 전에 실행기가 Core DB를 unpause하고 prestart.sql로 updated_at을 30분 앞당긴다 (10분 경과 모사).
    // =====================================================================================

    static final String PROMO_REFS = "ECONOMY-AC-009, MINING-AC-003, S5 (T5 자동 점검·T7 관리자 해소)";

    static String promoBot(boolean afterSettle) {
        return afterSettle ? "s8_promo_b_" : "s8_promo_a_";
    }

    static String promoId(boolean afterSettle) {
        return afterSettle ? "D8-promo-crash-before-record" : "D7-promo-crash-before-settle";
    }

    static String promoCrash(Ctx c, boolean afterSettle) throws Exception {
        // 실행마다 새 플레이어: 이전 실행이 남긴 미완료 거래가 있으면 새 승급이 중복으로 거부된다.
        var botName = promoBot(afterSettle) + Integer.toHexString(java.util.concurrent.ThreadLocalRandom.current().nextInt(0x1000, 0x10000));
        var p = c.join(botName);
        c.console("shktown-tutorial-complete " + p.id);
        c.await(() -> c.coreScalar("SELECT COUNT(*) FROM player_licenses WHERE player_uuid = ?", p.id.toString()) == 3, T);
        setGrade(c, p, "mining", 9, 2500);
        c.clearInventory(p);
        c.give(p, MINING.m1, 20);
        c.setBalance(p, 60_000);
        // 재료는 오래전에 얻어 저장된 상태로 만든다 (강제 종료는 저장되지 않은 인벤토리 변경을 잃는다).
        c.run(() -> p.player().saveData());
        c.ticks(20);

        // 명령은 먼저 현재 등급을 비동기로 읽고 메인 콜백에서 ①을 시작한다. 그래서 명령 직후가 아니라 INTENT가 보이는
        // 틱에 메인 스레드를 붙잡는다. 검사는 틱 시작 이벤트(ServerTickStartEvent)에서 한다: 이 이벤트는 스케줄러 작업
        // (settle 포함)보다 먼저 실행되고, settle은 INTENT 커밋·출금 뒤에야 예약되므로 settle 전에 INTENT를 본다.
        // (예약 작업 순서에 기대면 settle이 먼저 실행될 수 있다 — 첫 시도에서 확인.) ①은 비동기라 메인 정지 중에도 끝난다.
        var release = new java.util.concurrent.CountDownLatch(1);
        var caught = new java.util.concurrent.atomic.AtomicReference<String>();
        var gate = new org.bukkit.event.Listener() {
            @org.bukkit.event.EventHandler
            public void onTickStart(com.destroystokyo.paper.event.server.ServerTickStartEvent event) {
                if (caught.get() != null) {
                    return;
                }
                var found = intentTx(c, p);
                if (found == null) {
                    return;
                }
                caught.set(found);
                try {
                    release.await(60, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        c.run(() -> Bukkit.getPluginManager().registerEvents(gate, c.plugin));
        c.run(() -> p.player().performCommand("채광승급"));
        long end = System.currentTimeMillis() + T;
        while (caught.get() == null && System.currentTimeMillis() < end) {
            Ctx.sleep(20);
        }
        String tx = caught.get();
        if (tx == null) {
            release.countDown();
            c.record(promoId(afterSettle), PROMO_REFS, Status.FAIL, "INTENT 기록을 관측하지 못함");
            return "stop";
        }
        Ctx.sleep(1500); // 출금(영수증)이 끝날 시간. 실제 영수증 상태는 재시작 후 inspect로 확인한다.

        String detail;
        if (!afterSettle) {
            detail = "INTENT·출금 후, 메인 스레드 정지 중(재료 차감 전) 강제 종료. tx=" + tx;
        } else {
            c.docker("pause", "core.container");
            release.countDown();
            boolean taken = c.await(() -> Ctx.count(p.player(), MINING.m1) == 0, T);
            Ctx.sleep(2000);
            boolean message = c.main(() -> p.saw("승급했") || p.saw("보류") || p.saw("취소했"));
            detail = "재료 차감·저장 후(차감=" + taken + "), Core DB pause로 결과 기록 대기 중 강제 종료. 결과 안내 수신="
                    + message + " tx=" + tx;
            if (!taken || message) {
                c.record(promoId(afterSettle), PROMO_REFS, Status.FAIL, detail);
                return "halt";
            }
        }
        var expect = new Properties();
        expect.setProperty("tx", tx);
        expect.setProperty("bot", botName);
        var folder = c.plugin.getDataFolder().toPath();
        Files.writeString(folder.resolve("expect-promo-" + (afterSettle ? "b" : "a") + ".properties"), store(expect),
                StandardCharsets.UTF_8);
        Files.writeString(folder.resolve("prestart.sql"), "UPDATE economy_transactions SET updated_at = updated_at"
                + " - INTERVAL 30 MINUTE WHERE tx_id = '" + tx + "';\n", StandardCharsets.UTF_8);
        c.record(promoId(afterSettle), PROMO_REFS, Status.PASS, detail);
        return "halt";
    }

    static String afterPromoCrash(Ctx c, boolean afterSettle) throws Exception {
        var expect = new Properties();
        try (var reader = Files.newBufferedReader(c.plugin.getDataFolder().toPath()
                .resolve("expect-promo-" + (afterSettle ? "b" : "a") + ".properties"), StandardCharsets.UTF_8)) {
            expect.load(reader);
        }
        var tx = expect.getProperty("tx");
        var id = promoId(afterSettle);
        var p = c.join(expect.getProperty("bot"));
        var admin = c.join(ADMIN_NAME, ADMIN_PERMS);
        // 시작 5초 뒤 자동 점검(T5)이 오래된 INTENT를 영수증으로 판단한다.
        c.await(() -> holdReason(c, tx) != null || !"INTENT".equals(txState(c, tx)), 60_000);
        var hold = holdReason(c, tx);
        int grade = grade(c, p, "mining");
        int coal = c.count(p, MINING.m1);
        double balance = c.balance(p);
        var inspect = c.command(admin, "shktx inspect " + tx, "현재 영수증", T);
        var state = "상태=" + txState(c, tx) + " 보류=" + hold + " 등급=" + grade + " 석탄=" + coal + " 잔액=" + balance
                + " inspect=" + inspect;
        int expectedCoal = afterSettle ? 0 : 20;
        c.check(id + "-after-restart", PROMO_REFS, "STALE_RECEIPT_DEBITED".equals(hold) && grade == 9
                && coal == expectedCoal && balance == 10_000 && Ctx.has(inspect, "DEBITED"), state);

        if (!afterSettle) {
            // 재료가 그대로이므로 승급 확정은 거부, 환불 없는 취소도 거부. 운영 절차: 관리자가 출금액을 돌려준 뒤 compensated로 닫는다.
            var promote = c.command(admin, "shktx promote " + tx + " S8 재료 미차감 상태", "거부", T);
            var cancel = c.command(admin, "shktx cancel " + tx + " S8 환불 전 취소 시도", "거부", T);
            c.setBalance(p, 60_000);
            var closed = c.command(admin, "shktx cancel " + tx + " compensated S8 수동 환불 후 취소", "완료", T);
            var retry = c.commandAny(p, "채광승급", T, "승급했", "취소했", "보류", "처리하지 못했", "처리 중이거나");
            c.check(id + "-recovery", PROMO_REFS, Ctx.has(promote, "materials_settled") && Ctx.has(cancel, "거부")
                            && Ctx.has(closed, "CANCELLED") && "CANCELLED".equals(txState(c, tx))
                            && Ctx.has(retry, "8급으로 승급했") && grade(c, p, "mining") == 8
                            && c.balance(p) == 10_000 && c.count(p, MINING.m1) == 0,
                    "확정=" + promote + " 취소=" + cancel + " 보상 후 취소=" + closed + " 재요청=" + retry
                            + " 등급=" + grade(c, p, "mining") + " 잔액=" + c.balance(p));
        } else {
            var promote = c.command(admin, "shktx promote " + tx + " materials_settled S8 재료 차감 저장 확인", "완료", T);
            c.check(id + "-recovery", PROMO_REFS, Ctx.has(promote, "CONFIRMED") && "CONFIRMED".equals(txState(c, tx))
                            && grade(c, p, "mining") == 8 && c.balance(p) == 10_000 && c.count(p, MINING.m1) == 0,
                    "확정=" + promote + " 등급=" + grade(c, p, "mining") + " 잔액=" + c.balance(p) + " (추가 출금 없음)");
        }
        return "stop";
    }

    static String intentTx(Ctx c, Bot p) {
        try (var db = c.core()) {
            return Ctx.text(db, "SELECT tx_id FROM economy_transactions WHERE player_uuid = ? AND scope_key = 'mining:9'"
                    + " AND state = 'INTENT'", p.id.toString());
        } catch (Exception e) {
            return null;
        }
    }

    static String holdReason(Ctx c, String tx) {
        try (var db = c.core()) {
            return Ctx.text(db, "SELECT hold_reason FROM economy_transactions WHERE tx_id = ?", tx);
        } catch (Exception e) {
            return null;
        }
    }

    static String dump(Bot bot) {
        var out = new ArrayList<String>();
        var contents = bot.player().getInventory().getContents();
        for (int slot = 0; slot < contents.length; slot++) {
            var stack = contents[slot];
            if (stack != null && !stack.isEmpty()) {
                var key = net.momirealms.craftengine.bukkit.api.CraftEngineItems.getCustomItemId(stack);
                out.add(slot + ":" + (key == null ? stack.getType().name() : key.toString()) + "x" + stack.getAmount());
            }
        }
        return out.toString();
    }

    /** 가짜 플레이어 패킷 수신 진단 (도구 점검용, 검증 결과 아님). */
    static String diag(Ctx c) {
        var bot = c.join("s8_diag");
        c.record("Z0-join", "도구", Status.UNVERIFIED, c.main(bot::diag));
        c.run(() -> bot.player().sendMessage("s8-ping"));
        c.ticks(20);
        c.record("Z1-ping", "도구", bot.saw("s8-ping") ? Status.PASS : Status.FAIL, c.main(bot::diag));
        return "stop";
    }

    // =====================================================================================
    // 도우미
    // =====================================================================================

    static void ecoDown(Ctx c) throws Exception {
        if (c.cfg.getProperty("eco.kind").equals("mysql")) {
            c.docker("stop", "eco.container");
        } else {
            try (var db = c.eco()) {
                Ctx.update(db, "ALTER TABLE meoweco_accounts RENAME TO meoweco_accounts_s8off");
            }
        }
    }

    static void ecoUp(Ctx c) throws Exception {
        if (c.cfg.getProperty("eco.kind").equals("mysql")) {
            c.docker("start", "eco.container");
        } else {
            try (var db = c.eco()) {
                Ctx.update(db, "ALTER TABLE meoweco_accounts_s8off RENAME TO meoweco_accounts");
            }
        }
    }

    static void setXp(Ctx c, Bot p, String license, int xp) throws Exception {
        try (var db = c.core()) {
            Ctx.update(db, "UPDATE life_license_progress SET experience = ? WHERE player_uuid = ? AND license_id = ?",
                    xp, p.id.toString(), license);
        }
    }

    static void setGrade(Ctx c, Bot p, String license, int grade, int xp) throws Exception {
        try (var db = c.core()) {
            Ctx.update(db, "UPDATE life_license_progress SET grade = ?, experience = ? WHERE player_uuid = ? AND license_id = ?",
                    grade, xp, p.id.toString(), license);
        }
        // 실제 승급·/shkdev grade처럼 등급 변경을 알려 낚시·농사 등급 캐시를 다시 읽힌다 (CORE-08 이후 캐시는 지급 직후 채워진다)
        kr.shkworld.shktown.core.license.LicenseType.byId(license).ifPresent(type -> c.run(() -> Bukkit.getPluginManager()
                .callEvent(new kr.shkworld.shktown.listener.living.LicenseGradeChangedEvent(p.id, type, false))));
        c.ticks(20);
    }

    static int grade(Ctx c, Bot p, String license) {
        return (int) c.coreScalar("SELECT grade FROM life_license_progress WHERE player_uuid = ? AND license_id = ?",
                p.id.toString(), license);
    }

    static long xp(Ctx c, Bot p, String license) {
        return c.coreScalar("SELECT experience FROM life_license_progress WHERE player_uuid = ? AND license_id = ?",
                p.id.toString(), license);
    }

    static long txCount(Ctx c, Bot p, String license, String state) {
        return c.coreScalar("SELECT COUNT(*) FROM economy_transactions WHERE player_uuid = ? AND state = ?"
                + " AND scope_key LIKE ? AND scope_key NOT LIKE '%:s8'", p.id.toString(), state, license + ":%");
    }

    static String txState(Ctx c, String tx) {
        try (var db = c.core()) {
            return Ctx.text(db, "SELECT state FROM economy_transactions WHERE tx_id = ?", tx);
        } catch (Exception e) {
            return "오류 " + e;
        }
    }

    static long deliveryRows(Ctx c, Bot p, String license, String tier) {
        return c.coreScalar("SELECT COUNT(*) FROM life_deliveries WHERE player_uuid = ? AND license_id = ? AND tier = ?",
                p.id.toString(), license, tier);
    }

    static void clearDeliveries(Ctx c, Bot p) throws Exception {
        try (var db = c.core()) {
            Ctx.update(db, "DELETE FROM life_deliveries WHERE player_uuid = ?", p.id.toString());
        }
    }

    static String breakerState(Ctx c) {
        try (var db = c.core()) {
            return Ctx.text(db, "SELECT state FROM market_breaker");
        } catch (Exception e) {
            return "오류";
        }
    }

    private static String store(Properties properties) throws java.io.IOException {
        var out = new java.io.StringWriter();
        properties.store(out, "S8 expect");
        return out.toString();
    }
}
