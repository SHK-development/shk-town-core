package kr.shkworld.shktown.s8;

import com.xiaoyiluck.meoweco.api.MeowEcoAPI;
import kr.shkworld.shktown.s8.Ctx.Status;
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
 * S8 시나리오. 단계(phase)마다 서버를 새로 시작한다. 각 시나리오 ID와 대응 AC·위험은 tools/s8/README.md와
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
            "shktown.economy.resolve"};

    static String run(Ctx c) throws Exception {
        return switch (c.phase) {
            case "main" -> main(c);
            case "after-halt" -> afterHalt(c);
            case "trip-pending" -> tripPending(c);
            case "after-trip" -> afterTrip(c);
            case "variant" -> variant(c);
            case "nodb" -> noDb(c);
            case "g2-version" -> g2Version(c);
            case "g2-runtime" -> g2Runtime(c);
            case "diag" -> diag(c);
            case "crash" -> crash(c);
            case "after-crash" -> afterCrash(c);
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

    // ---------- A ----------

    static void bootChecks(Ctx c) throws Exception {
        c.scenario("A1-core-enabled", "ALPHA-5.1, LICENSE-AC-007", () -> {
            boolean enabled = c.main(() -> Bukkit.getPluginManager().isPluginEnabled("SHKTown"));
            var log = c.serverLog();
            c.check("A1-core-enabled", "ALPHA-5.1, LICENSE-AC-007", enabled && !log.contains("생활 직업을 초기화하지 못했습니다")
                            && !log.contains("생활 라이센스 DB를 초기화하지 못했습니다"),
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
                    "shktown:logging_apple");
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
            c.check("A6-market-startup", "MARKET-DEC-007", ok && log.contains("상점 보호를 켰습니다"),
                    "보호 켜짐=" + log.contains("상점 보호를 켰습니다") + ", DB 상태 확인=" + ok);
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
            c.console("shktown-tutorial-complete " + id);
            boolean granted = c.await(() -> c.coreScalar("SELECT COUNT(*) FROM life_license_progress WHERE player_uuid = ?"
                    + " AND grade = 9 AND experience = 0", id) == 3, T);
            c.check("B1-grant", "LICENSE-AC-008", granted, "생활 라이선스 3종 9급 0XP="
                    + c.coreScalar("SELECT COUNT(*) FROM life_license_progress WHERE player_uuid = ?", id));
        });
        c.scenario("B2-regrant", "LICENSE-AC-009", () -> {
            setXp(c, player, "mining", 123);
            c.console("shktown-tutorial-complete " + id);
            Ctx.sleep(3000);
            long rows = c.coreScalar("SELECT COUNT(*) FROM player_licenses WHERE player_uuid = ?", id);
            long xp = xp(c, player, "mining");
            c.check("B2-regrant", "LICENSE-AC-009", rows == 3 && xp == 123, "재지급 후 라이선스=" + rows + ", XP 유지=" + xp);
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
            var lines = c.command(player, "shktown-tutorial-complete " + other, "콘솔에서만", 5000);
            Ctx.sleep(1000);
            long rows = c.coreScalar("SELECT COUNT(*) FROM player_licenses WHERE player_uuid = ?", other);
            c.check("B4-player-denied", "LICENSE-AC-011", Ctx.has(lines, "콘솔에서만") && rows == 0, "응답=" + lines);
        });
    }

    static void noLicense(Ctx c) {
        c.scenario("E0-no-license", "RESOURCE-NODE-AC-003", () -> {
            var bot = c.join("s8_nolicense");
            var a = c.command(bot, "채광", "튜토리얼을 완료해", T);
            var b = c.command(bot, "채광승급", "라이센스가 필요합니다", T);
            var d = c.command(bot, "벌목", "튜토리얼을 완료해", T);
            c.check("E0-no-license", "RESOURCE-NODE-AC-003",
                    Ctx.has(a, "채광 라이센스를 받아주세요") && Ctx.has(b, "채광 라이센스가 필요합니다")
                            && Ctx.has(d, "벌목 라이센스를 받아주세요"), "채광=" + a + " 승급=" + b + " 벌목=" + d);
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
            var lines = c.commandAny(p, cmd, T, "승급했습니다", "취소했습니다", "보류", "처리하지 못했습니다");
            c.check("D1-promote-" + job.license, refs, Ctx.has(lines, "8급으로 승급했습니다") && grade(c, p, job.license) == 8
                            && c.balance(p) == 10_000 && c.count(p, job.m1) == 0
                            && txCount(c, p, job.license, "CONFIRMED") == 1,
                    "응답=" + lines + " 등급=" + grade(c, p, job.license) + " 잔액=" + c.balance(p) + " 재료="
                            + c.count(p, job.m1) + " XP=" + xp(c, p, job.license));
        });
        c.scenario("D2-xp-short-" + job.license, refs, () -> {
            setGrade(c, p, job.license, 8, 4999);
            c.give(p, job.m1, 50);
            c.setBalance(p, 200_000);
            var lines = c.command(p, cmd, "부족합니다", T);
            c.check("D2-xp-short-" + job.license, refs, Ctx.has(lines, "XP 또는") && grade(c, p, job.license) == 8
                    && c.balance(p) == 200_000 && c.count(p, job.m1) == 50, "응답=" + lines);
        });
        c.scenario("D3-material-short-" + job.license, refs, () -> {
            setGrade(c, p, job.license, 8, 5000);
            c.clearInventory(p);
            c.give(p, job.m1, 49);
            var lines = c.command(p, cmd, "부족합니다", T);
            c.check("D3-material-short-" + job.license, refs, Ctx.has(lines, "XP 또는") && grade(c, p, job.license) == 8
                    && c.balance(p) == 200_000 && c.count(p, job.m1) == 49, "응답=" + lines);
        });
        c.scenario("D4-balance-short-" + job.license, refs, () -> {
            c.give(p, job.m1, 1);
            c.setBalance(p, 99_999);
            long cancelled = txCount(c, p, job.license, "CANCELLED");
            var lines = c.commandAny(p, cmd, T, "승급했습니다", "취소했습니다", "보류", "처리하지 못했습니다");
            c.check("D4-balance-short-" + job.license, refs,
                    Ctx.has(lines, "취소했습니다") && grade(c, p, job.license) == 8 && c.balance(p) == 99_999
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
            c.await(() -> p.saw("승급했습니다") || p.saw("취소했습니다") || p.saw("보류"), T);
            Ctx.sleep(2000);
            var lines = c.main(p::take);
            c.check("D5-double-" + job.license, "ECONOMY-AC-008, RESOURCE-NODE-AC-010" + (job == MINING ? ", MINING-AC-003" : ""),
                    Ctx.has(lines, "이전 요청이 처리 중입니다") && Ctx.has(lines, "7급으로 승급했습니다")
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
        var done = "일일 " + job.name + " 납품을 완료했습니다";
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
            var lines = c.command(p, deliver + " " + job.t1, "오늘 이미", T);
            c.check("E2-deliver-again-" + job.license, "ECONOMY-AC-010, " + jobAc, Ctx.has(lines, "오늘 이미 완료")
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
            // 실제 자정 대신 오늘 기록을 어제 날짜로 바꿔 일자 경계를 모사한다.
            try (var db = c.core()) {
                Ctx.update(db, "UPDATE life_deliveries SET day_number = day_number - 1 WHERE player_uuid = ? AND license_id = ?"
                        + " AND tier = ?", p.id.toString(), job.license, job.t1);
            }
            var lines = c.command(p, deliver + " " + job.t1, done, T);
            long today = LocalDate.now(ZoneId.of("Asia/Seoul")).toEpochDay();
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
                p.player().performCommand(deliver + " " + job.t1);
                p.player().performCommand(deliver + " " + job.t1);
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
            var a = c.command(p, job.name + "교환 " + job.exMoney, "교환했습니다", T);
            var b = c.command(p, job.name + "교환 " + job.exBox, "교환했습니다", T);
            var none = c.command(p, job.name + "교환 " + job.exMoney, "부족합니다", T);
            c.check("E7-exchange-" + job.license, job == MINING ? "MINING-AC-004, ECONOMY-AC-010" : "ECONOMY-AC-010",
                    Ctx.has(a, "교환했습니다") && Ctx.has(b, "교환했습니다") && Ctx.has(none, "재료가 부족합니다")
                            && c.balance(p) == job.exMoneyReward && c.count(p, job.exBoxReward) == 1
                            && c.count(p, job.exMoneyItem) == 0 && c.count(p, job.exBoxItem) == 0,
                    "응답=" + a + b + none + " 잔액=" + c.balance(p));
        });
        c.scenario("E8-tool-" + job.license, (job == MINING ? "MINING-AC-005, " : "") + "RESOURCE-NODE-DEC-004", () -> {
            c.clearInventory(p);
            c.setBalance(p, 49);
            var fail = c.command(p, job.name + " " + job.toolBuy, "실패했습니다", T);
            c.setBalance(p, 50);
            var ok = c.command(p, job.name + " " + job.toolBuy, "구매했습니다", T);
            c.check("E8-tool-" + job.license, (job == MINING ? "MINING-AC-005, " : "") + "RESOURCE-NODE-DEC-004", Ctx.has(fail, "실패했습니다")
                    && Ctx.has(ok, "구매했습니다") && c.balance(p) == 0 && c.count(p, job.tool) == 1, "응답=" + fail + ok);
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
                p.player().performCommand("채광납품 석탄");
                p.player().performCommand("벌목납품 e");
            });
            Ctx.sleep(5000);
            var lines = c.main(p::take);
            long done = lines.stream().filter(l -> l.contains("납품을 완료했습니다")).count();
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
                c.command(p, second, "납품을 완료했습니다", T);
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
                    p.player().performCommand("채광교환 유황");
                    p.player().performCommand("벌목교환 묘목");
                });
            }
            Ctx.sleep(2000);
            var lines = c.main(p::take);
            long mined = lines.stream().filter(l -> l.contains("채광 부산물을 교환했습니다")).count();
            long logged = lines.stream().filter(l -> l.contains("벌목 부산물을 교환했습니다")).count();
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
            c.await(() -> p.saw("승급했습니다") || p.saw("취소") || p.saw("보류"), T);
            Ctx.sleep(2000);
            var first = c.main(p::take);
            var rest = Ctx.has(first, "채광 8급") ? "벌목승급" : "채광승급";
            var second = c.commandAny(p, rest, T, "승급했습니다", "취소했습니다", "보류");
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
            var promote = c.commandAny(p, "채광승급", 60_000, "승급했습니다", "취소했습니다", "보류", "처리하지 못했습니다",
                    "결제 시스템");
            long promoteMs = System.currentTimeMillis() - before;
            var deliver = c.commandAny(p, "채광납품 석탄", 60_000, "지급하지 못했습니다", "완료했습니다", "처리하지 못했습니다");
            var tool = c.commandAny(p, "채광 곡괭이구매", 60_000, "실패했습니다", "구매했습니다");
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
                            && Ctx.has(deliver, "보상금을 지급하지 못했습니다") && reserved == 0 && Ctx.has(tool, "실패했습니다")
                            && pickaxes == 0,
                    "승급=" + promote + " (" + promoteMs + "ms) 납품=" + deliver + " 도구=" + tool + " 등급=" + grade
                            + " 잔액=" + balance + " 재료=" + coal + " INTENT=" + intent + " 납품 예약=" + reserved);
            var retry = c.command(p, "채광납품 석탄", "완료했습니다", T);
            c.check("F2b-deliver-after-recovery", "RESOURCE-NODE-RISK-002", Ctx.has(retry, "완료했습니다"), "응답=" + retry);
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
            var promote = c.commandAny(p, "채광승급", 60_000, "처리하지 못했습니다", "승급했습니다", "취소", "보류");
            var deliver = c.commandAny(p, "채광납품 석탄", 60_000, "처리하지 못했습니다", "지급하지 못했습니다", "완료했습니다");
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
            boolean raised = c.main(() -> p.player().isHandRaised());
            boolean got = c.await(() -> Ctx.count(p.player(), MINING.m1) > 0, 30_000);
            long xp = xp(c, p, "mining");
            c.run(p::stopUsing);
            if (got && xp == 2) {
                c.record("C1-harvest-attempt", refs, Status.PASS, "가짜 플레이어 채집 성공: 석탄 "
                        + c.count(p, MINING.m1) + ", XP " + xp);
            } else {
                c.record("C1-harvest-attempt", refs, Status.DEVELOPER, "가짜 플레이어로 채집 자동화 실패 (손 들기=" + raised
                        + ", 재료=" + got + ", XP=" + xp + "). 실제 클라이언트 확인 필요");
            }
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
        var lines = c.command(k, "채광납품 석탄", "납품을 완료했습니다", T);
        c.check("E9-deliver-before-halt", "ECONOMY-AC-009, RESOURCE-NODE-RISK-003, S7 D4", Ctx.has(lines, "납품을 완료했습니다"),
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
            var buy = c.command(p, "벌목 도끼구매", "구매했습니다", T);
            var exchange = c.command(p, "벌목교환 사과", "준비되지 않았습니다", T);
            var deliver = c.command(p, "벌목납품 e", "준비되지 않았습니다", T);
            c.check("A8-old-woodcutting-config", "RESOURCE-NODE-AC-008, MINING-RISK-002",
                    log.contains("벌목 설정에 없어 꺼진 기능: 교환, 일일 납품") && Ctx.has(buy, "구매했습니다")
                            && Ctx.has(exchange, "준비되지 않았습니다") && Ctx.has(deliver, "준비되지 않았습니다"),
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
        return "stop";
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
            c.check("B6-empty-jdbc-url", "LICENSE-AC-003·012, MARKET-AC-010", log.contains("database.jdbc-url 설정이 비어 있습니다")
                            && log.contains("상점 거래는 차단 상태로 남습니다") && enabled && sell.equals("API_CANCEL")
                            && Ctx.has(job, "활성화되어 있지 않습니다") && Ctx.has(tx, "활성화되어 있지 않습니다"),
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
            c.check("G8-version-mismatch", "MARKET-AC-013, MARKET-DEC-007", log.contains("상점 보호 기능을 켜지 못했습니다")
                            && normal.kickReason != null && normal.kickReason.contains("서버 점검 중") && bypassOnline
                            && Ctx.has(notice, "점검 접속") && buy.equals("API_CANCEL") && Ctx.has(reset, "거부"),
                    "일반 퇴장=" + normal.kickReason + " bypass 접속=" + bypassOnline + " 안내=" + notice + " bypass 구매=" + buy
                            + " status=" + status + " 해제=" + reset);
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
                            && bypass.online() && again.kickReason != null && c.serverLog().contains("운영 중 상점 보호 기능이 꺼졌습니다"),
                    "접속자 퇴장=" + normal.kickReason + " bypass 유지=" + bypass.online() + " 재접속=" + again.kickReason);
        });
        return "stop";
    }

    // =====================================================================================
    // crash / after-crash: 납품 직후 강제 종료의 인벤토리 정합 (단독 재실행용, 인벤토리 전체 기록)
    // =====================================================================================

    static final String CRASH_BOT = "s8_crash2";

    static String crash(Ctx c) throws Exception {
        var k = c.join(CRASH_BOT);
        c.console("shktown-tutorial-complete " + k.id);
        c.await(() -> c.coreScalar("SELECT COUNT(*) FROM player_licenses WHERE player_uuid = ?", k.id.toString()) == 3, T);
        clearDeliveries(c, k);
        c.clearInventory(k);
        c.setBalance(k, 1000);
        c.give(k, MINING.m1, 30);
        c.ticks(20);
        var lines = c.command(k, "채광납품 석탄", "납품을 완료했습니다", T);
        c.record("E10-crash-before", "ECONOMY-AC-009, RESOURCE-NODE-RISK-003, S7 D4", Ctx.has(lines, "납품을 완료했습니다") ? Status.PASS : Status.FAIL,
                "응답=" + lines + " 강제 종료 직전 인벤토리=" + c.main(() -> dump(k)) + " 잔액=" + c.balance(k));
        return "halt";
    }

    static String afterCrash(Ctx c) {
        var k = c.join(CRASH_BOT);
        int coal = c.count(k, MINING.m1);
        int box = c.count(k, MINING.box);
        double balance = c.balance(k);
        c.check("E10-crash-after", "ECONOMY-AC-009, RESOURCE-NODE-RISK-003, S7 D4", coal == 0 && box == 1 && balance == 31_000,
                "재시작 후 석탄=" + coal + " 상자=" + box + " 잔액=" + balance + " 인벤토리=" + c.main(() -> dump(k)));
        return "stop";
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
