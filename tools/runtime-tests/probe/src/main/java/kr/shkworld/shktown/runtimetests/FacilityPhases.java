package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.Phases.T;
import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.LOG_E;

import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BundleMeta;

/**
 * 시설 시연 경로 검증: 편의점 매입(`/shkstore sell`, 개당 1원)과 잠수 알바(`/shkjob`, `/알바`, 10분 급여·국고 차감).
 * NPC 우클릭·실제 화면 클릭은 검증하지 않는다 (콘솔 명령과 클릭 이벤트 직접 호출). 알바 급여는 근무 시작 시각을
 * 10분 앞당겨 지급 시점을 만든다 (실제 10분을 기다리지 않는다).
 */
final class FacilityPhases {
    static final String REFS = "facility 편의점·알바 (시연 경로)";
    private static final String TREASURY_SQL = "SELECT balance FROM treasury_accounts WHERE account_id = 'treasury'";

    private FacilityPhases() {}

    static String run(Ctx c) {
        c.scenario("ROUTE-store-flow", REFS, () -> store(c));
        c.scenario("ROUTE-parttime-flow", REFS, () -> parttime(c));
        return "stop";
    }

    private static boolean sold(Ctx c, Bot p, int raw) {
        return WorkbenchPhases.click(c, p, raw, ClickType.LEFT, InventoryAction.PICKUP_ALL, -1);
    }

    private static void store(Ctx c) {
        var p = c.join("fc_store");
        c.clearInventory(p);
        c.setBalance(p, 0);
        c.run(p::take);

        // 일반 계정은 매입 화면을 직접 열 수 없다 (편의점 NPC가 콘솔로 연다)
        var denied = c.command(p, "shkstore sell " + p.name, "권한이 없습니다", T);
        boolean refused = Ctx.has(denied, "권한이 없습니다") && c.main(() -> p.player().getOpenInventory().getTopInventory().getSize()) != 9;

        c.give(p, LOG_E, 15);
        c.run(() -> p.player().getInventory().setItem(1, new ItemStack(Material.DIAMOND, 10)));
        c.run(() -> {
            var bundle = new ItemStack(Material.BUNDLE);
            bundle.editMeta(BundleMeta.class, meta -> meta.addItem(new ItemStack(Material.DIAMOND, 1)));
            p.player().getInventory().setItem(2, bundle);
        });
        c.console("shkstore sell " + p.name);
        boolean opened = c.await(() -> c.main(() -> p.player().getOpenInventory().getTopInventory().getSize()) == 9, T);
        // 가방 칸 0·1·2 = 화면 raw 36·37·38

        // 1) 꾸러미(내용물 있음)는 매입하지 않는다
        sold(c, p, 38);
        sold(c, p, 4);
        boolean bundleKept = c.main(() -> p.player().getInventory().getItem(2) != null) && c.balance(p) == 0;

        // 2) 고른 뒤 내용이 바뀌면 팔지 않는다
        sold(c, p, 37);
        c.run(() -> p.player().getInventory().getItem(1).setAmount(5));
        sold(c, p, 4);
        boolean changedKept = c.main(() -> p.player().getInventory().getItem(1).getAmount()) == 5
                && c.balance(p) == 0;

        // 3) 정상 판매: 15개 → 15원, 가방에서 사라짐
        sold(c, p, 36);
        boolean armed = c.main(() -> p.player().getOpenInventory().getTopInventory().getItem(4).getType()) == Material.EMERALD;
        sold(c, p, 4);
        boolean paid = c.await(() -> c.balance(p) == 15, T);
        int left = c.count(p, LOG_E);
        // 4) 같은 확인 버튼을 다시 눌러도 두 번 지급되지 않는다
        sold(c, p, 4);
        c.ticks(10);
        boolean once = c.balance(p) == 15;
        c.run(() -> p.player().closeInventory());
        c.check("ROUTE-store-flow", REFS, refused && opened && bundleKept && changedKept && armed && paid && left == 0 && once,
                "일반 계정 거절=" + refused + " 열림=" + opened + " 꾸러미 보존=" + bundleKept + " 변경 시 보존=" + changedKept
                        + " 확인 버튼=" + armed + " 판매 15원=" + paid + "(잔액 " + c.balance(p) + ") 남은 원목=" + left + " 재클릭 중복 없음=" + once);
    }

    private static Object shifts(Ctx c) throws Exception {
        var executor = c.main(() -> Bukkit.getPluginCommand("알바").getExecutor());
        var field = executor.getClass().getDeclaredField("shifts");
        field.setAccessible(true);
        return field.get(executor);
    }

    private static void parttime(Ctx c) throws Exception {
        var p = c.join("fc_job");
        var other = c.join("fc_job2");
        for (var bot : new Bot[] {p, other}) {
            c.clearInventory(bot);
            c.setBalance(bot, 0);
            // 바닥에 선 상태에서 근무를 시작한다
            c.run(() -> {
                var world = Bukkit.getWorlds().getFirst();
                int x = bot == p ? 20 : 24;
                var spot = new Location(world, x + 0.5, world.getHighestBlockYAt(x, 20) + 1, 20.5);
                bot.player().teleport(spot);
            });
        }
        c.ticks(10);
        c.console("shktreasury deposit treasury 100000 runtime-parttime");
        boolean funded = c.await(() -> c.coreScalar(TREASURY_SQL) >= 100000, T);
        long treasuryBefore = c.coreScalar(TREASURY_SQL);

        c.run(p::take);
        c.console("shkjob start " + p.name + " store");
        boolean started = c.await(() -> p.saw("근무를 시작합니다"), T);

        // 같은 자리는 동시에 1명, 근무 중에는 블록을 부술 수 없다
        c.run(other::take);
        c.console("shkjob start " + other.name + " store");
        boolean occupied = c.await(() -> other.saw("다른 사람이 근무 중인 자리"), T);
        boolean breakBlocked = c.main(() -> {
            var block = p.player().getLocation().subtract(0, 1, 0).getBlock();
            var event = new BlockBreakEvent(block, p.player());
            Bukkit.getPluginManager().callEvent(event);
            return event.isCancelled();
        });

        // 10분 전에는 급여가 없다
        c.sleep(3_000);
        boolean noEarly = c.balance(p) == 0 && c.coreScalar(TREASURY_SQL) == treasuryBefore;

        // 근무 시작 시각을 10분 앞당겨 첫 급여 시점을 만든다 (실제 10분을 기다리지 않는다)
        var map = (Map<?, ?>) shifts(c);
        var shift = c.main(() -> map.get(p.id));
        var startedAt = shift.getClass().getDeclaredField("startedAt");
        startedAt.setAccessible(true);
        c.run(() -> {
            try {
                startedAt.setLong(shift, startedAt.getLong(shift) - 601_000);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        });
        boolean paid = c.await(() -> c.balance(p) == 1500, T);
        c.sleep(3_000);
        long ledger = c.coreScalar("SELECT COUNT(*) FROM treasury_entries WHERE account_id = 'treasury' AND ref_key LIKE 'parttime:%'");
        boolean exactlyOnce = c.balance(p) == 1500 && ledger == 1 && c.coreScalar(TREASURY_SQL) == treasuryBefore - 1500;
        boolean message = p.saw("원을 받았습니다");

        // 그만두기: 상태 확인 → 퇴근 → 근무 중 아님, 자리 비워짐
        var quit = c.command(p, "알바 그만두기", "퇴근했습니다", T);
        var idle = c.command(p, "알바", "근무 중이 아닙니다", T);
        boolean quitOk = Ctx.has(quit, "퇴근했습니다. 받은 급여") && Ctx.has(idle, "근무 중이 아닙니다");

        // 순간이동하면 근무가 끝난다, 접속을 끊으면 자리가 비워진다
        c.run(p::take);
        c.console("shkjob start " + p.name + " store");
        boolean again = c.await(() -> p.saw("근무를 시작합니다"), T);
        c.run(() -> p.player().teleport(p.player().getLocation().add(2, 0, 0)));
        boolean moved = c.await(() -> p.saw("근무 자리를 벗어나"), T);
        c.run(other::take);
        c.console("shkjob start " + other.name + " store");
        boolean otherStarted = c.await(() -> other.saw("근무를 시작합니다"), T);
        c.run(other::quit);
        var third = c.join("fc_job3");
        c.run(() -> third.player().teleport(new Location(Bukkit.getWorlds().getFirst(), 28.5,
                Bukkit.getWorlds().getFirst().getHighestBlockYAt(28, 20) + 1, 20.5)));
        c.ticks(10);
        c.run(third::take);
        c.console("shkjob start " + third.name + " store");
        boolean freed = c.await(() -> third.saw("근무를 시작합니다"), T);
        c.console("shkjob stop " + third.name);

        c.check("ROUTE-parttime-flow", REFS, funded && started && occupied && breakBlocked && noEarly && paid && exactlyOnce
                        && message && quitOk && again && moved && otherStarted && freed,
                "국고 준비=" + funded + " 근무 시작=" + started + " 같은 자리 거절=" + occupied + " 블록 파괴 차단=" + breakBlocked
                        + " 10분 전 무급=" + noEarly + " 급여 1500=" + paid + "(잔액 " + c.balance(p) + ") 정확히 1회=" + exactlyOnce
                        + "(장부 " + ledger + "건, 국고 " + treasuryBefore + "→" + c.coreScalar(TREASURY_SQL) + ") 급여 문구=" + message
                        + " 퇴근·상태=" + quitOk + " 재시작=" + again + " 순간이동 종료=" + moved + " 다른 계정 근무=" + otherStarted
                        + " 접속 종료 후 자리 비움=" + freed);
    }
}
