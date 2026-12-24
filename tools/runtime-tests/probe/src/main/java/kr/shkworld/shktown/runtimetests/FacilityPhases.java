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
        c.scenario("ROUTE-parttime-move", REFS, () -> parttimeMove(c));
        c.scenario("ROUTE-parttime-jump", REFS, () -> parttimeJump(c));
        c.scenario("ROUTE-gift-flow", REFS, () -> gift(c));
        c.scenario("ROUTE-gift-gui", REFS + " POL-060", () -> giftGui(c));
        c.scenario("ROUTE-gift-pages", REFS + " POL-060", () -> giftPages(c));
        c.scenario("ST-quit-sum", "창고 접속 종료 안전 (QA S-1)", () -> storageQuit(c));
        c.scenario("ROUTE-credit-flow", REFS, () -> credit(c));
        c.scenario("ROUTE-credit-card", "economy.md 7.9 크레딧 카드 (T-CORE-031)", () -> creditCard(c));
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
        // 권한 선언이 있으면 Paper가 명령 단계에서 거절한다(문구는 서버 버전에 따라 다르다). 문구가 아니라 실제 효과가 없음을 확인한다.
        var denied = c.command(p, "shkstore sell " + p.name, null, 1500);
        boolean refused = c.main(() -> p.player().getOpenInventory().getTopInventory().getSize()) != 9;

        // 접속 직후 지급되는 스마트폰(SMARTPHONE-REQ)이 빈 칸 0에 들어오므로 원목은 칸 0에 직접 둔다
        c.run(() -> p.player().getInventory().setItem(0, Ctx.item(LOG_E, 15)));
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

        // POLICIES-POL-071: 도축 입장권도 기존 편의점 매입(개당 1원)을 따른다 (입장권 전용 매입 금지 없음)
        c.clearInventory(p);
        c.setBalance(p, 0);
        c.run(() -> p.player().getInventory().setItem(0, Ctx.item("shktown:slaughter_ticket", 2)));
        c.console("shkstore sell " + p.name);
        boolean reopened = c.await(() -> c.main(() -> p.player().getOpenInventory().getTopInventory().getSize()) == 9, T);
        sold(c, p, 36);
        sold(c, p, 4);
        boolean ticketSold = c.await(() -> c.balance(p) == 2, T) && c.count(p, "shktown:slaughter_ticket") == 0;
        c.run(() -> p.player().closeInventory());
        c.check("ROUTE-store-ticket", REFS + ", POLICIES-POL-071", reopened && ticketSold,
                "열림=" + reopened + " 입장권 2장 매입=" + ticketSold + " 잔액=" + c.balance(p) + " 남은 입장권="
                        + c.count(p, "shktown:slaughter_ticket"));
        c.check("ROUTE-store-flow", REFS, refused && opened && bundleKept && changedKept && armed && paid && left == 0 && once,
                "일반 계정 거절=" + refused + "(응답 " + denied + ")" + " 열림=" + opened + " 꾸러미 보존=" + bundleKept + " 변경 시 보존=" + changedKept
                        + " 확인 버튼=" + armed + " 판매 15원=" + paid + "(잔액 " + c.balance(p) + ") 남은 원목=" + left + " 재클릭 중복 없음=" + once);
    }

    static Object shifts(Ctx c) throws Exception {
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
        boolean started = c.await(() -> p.saw("근무를 시작했습니다"), T);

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
        // 급여 성공 채팅은 없다 (반복 피드백 축소). 액션바의 받은 급여로만 보인다.
        boolean message = !p.saw("원을 받았");

        // 그만두기: 상태 확인 → 퇴근 → 근무 중 아님, 자리 비워짐
        var quit = c.command(p, "알바 그만두기", "퇴근했", T);
        var idle = c.command(p, "알바", "근무 중이 아", T);
        boolean quitOk = Ctx.has(quit, "퇴근했습니다. 받은 급여") && Ctx.has(idle, "근무 중이 아");

        // 순간이동하면 근무가 끝난다, 접속을 끊으면 자리가 비워진다
        c.run(p::take);
        c.console("shkjob start " + p.name + " store");
        boolean again = c.await(() -> p.saw("근무를 시작했습니다"), T);
        c.run(() -> p.player().teleport(p.player().getLocation().add(2, 0, 0)));
        boolean moved = c.await(() -> p.saw("근무 자리를 벗어나"), T);
        c.run(other::take);
        c.console("shkjob start " + other.name + " store");
        boolean otherStarted = c.await(() -> other.saw("근무를 시작했습니다"), T);
        c.run(other::quit);
        var third = c.join("fc_job3");
        c.run(() -> third.player().teleport(new Location(Bukkit.getWorlds().getFirst(), 28.5,
                Bukkit.getWorlds().getFirst().getHighestBlockYAt(28, 20) + 1, 20.5)));
        c.ticks(10);
        c.run(third::take);
        c.console("shkjob start " + third.name + " store");
        boolean freed = c.await(() -> third.saw("근무를 시작했습니다"), T);
        c.console("shkjob stop " + third.name);

        c.check("ROUTE-parttime-flow", REFS, funded && started && occupied && breakBlocked && noEarly && paid && exactlyOnce
                        && message && quitOk && again && moved && otherStarted && freed,
                "국고 준비=" + funded + " 근무 시작=" + started + " 같은 자리 거절=" + occupied + " 블록 파괴 차단=" + breakBlocked
                        + " 10분 전 무급=" + noEarly + " 급여 1500=" + paid + "(잔액 " + c.balance(p) + ") 정확히 1회=" + exactlyOnce
                        + "(장부 " + ledger + "건, 국고 " + treasuryBefore + "→" + c.coreScalar(TREASURY_SQL) + ") 급여 채팅 없음=" + message
                        + " 퇴근·상태=" + quitOk + " 재시작=" + again + " 순간이동 종료=" + moved + " 다른 계정 근무=" + otherStarted
                        + " 접속 종료 후 자리 비움=" + freed);
    }

    /**
     * QA-03: 근무 중 클라이언트 이동 입력(이동 패킷)이 근무를 끝내지 않고 위치만 고정하는가.
     * 이동 패킷을 서버 패킷 처리기에 직접 넣어 PlayerMoveEvent → 위치 보정 경로를 실제로 탄다. 실제 키 입력은 아니다.
     */
    private static void parttimeMove(Ctx c) throws Exception {
        var p = c.join("fc_mv");
        var free = c.join("fc_mv_free");
        for (var bot : new Bot[] {p, free}) {
            c.clearInventory(bot);
            c.run(() -> {
                var world = Bukkit.getWorlds().getFirst();
                int x = bot == p ? 20 : 26;
                bot.player().teleport(new Location(world, x + 0.5, world.getHighestBlockYAt(x, 30) + 1, 30.5));
                // 샌드박스에는 MythicMobs 몬스터가 있다. 근무로 제자리에 고정된 계정이 맞아 죽으면 검증이 끊기므로 무적으로 둔다.
                bot.player().setInvulnerable(true);
            });
        }
        c.ticks(10);
        // 대조: 근무 중이 아닌 계정은 같은 이동 패킷으로 실제로 움직인다 (이동 입력 재현 경로가 동작하는지)
        double freeBefore = c.main(() -> free.player().getLocation().getX());
        c.run(() -> free.sendMove(1.0, 0));
        c.ticks(5);
        double freeMoved = c.main(() -> free.player().getLocation().getX()) - freeBefore;

        c.console("shktreasury deposit treasury 100000 runtime-parttime-move");
        boolean funded = c.await(() -> c.coreScalar(TREASURY_SQL) >= 100000, T);
        c.run(p::take);
        c.console("shkjob start " + p.name + " store");
        boolean started = c.await(() -> p.saw("근무를 시작했습니다"), T);
        var map = (Map<?, ?>) shifts(c);

        var before = c.main(() -> p.player().getLocation().clone());
        // 진단: 이동 입력이 만드는 텔레포트 이벤트의 원인·좌표를 남긴다 (실패 시 원인 분석용)
        var trace = new java.util.concurrent.CopyOnWriteArrayList<String>();
        var tracer = new org.bukkit.event.Listener() { };
        Bukkit.getPluginManager().registerEvent(org.bukkit.event.player.PlayerTeleportEvent.class, tracer,
                org.bukkit.event.EventPriority.MONITOR, (listener, event) -> {
                    var tp = (org.bukkit.event.player.PlayerTeleportEvent) event;
                    if (tp.getPlayer().getUniqueId().equals(p.id)) {
                        trace.add(tp.getCause() + " " + tp.getFrom().toVector() + "->" + tp.getTo().toVector());
                    }
                }, c.plugin);
        c.run(() -> p.sendMove(1.0, 0));
        c.ticks(5);
        boolean stillWorking = c.main(() -> map.containsKey(p.id));
        boolean noLeaveMessage = !p.saw("근무 자리를 벗어나");
        double drift = c.main(() -> p.player().getLocation().distance(before));
        // 시점만 돌리는 입력도 근무를 끝내지 않는다
        c.run(() -> p.sendLook(90f, 10f));
        c.ticks(5);
        boolean lookOk = c.main(() -> map.containsKey(p.id));
        // 여러 번 연속 이동 입력
        for (int i = 0; i < 5; i++) {
            c.run(() -> p.sendMove(0.3, 0.3));
            c.ticks(1);
        }
        boolean repeatedOk = c.main(() -> map.containsKey(p.id));
        double drift2 = c.main(() -> p.player().getLocation().distance(before));
        // 퇴근 후에는 다시 움직일 수 있다
        var quit = c.command(p, "알바 그만두기", "퇴근했", T);
        // 퇴근 문구는 ROUTE-parttime-flow가 검증한다. 여기서는 근무 기록이 실제로 지워졌는지를 본다.
        boolean shiftGone = c.main(() -> !map.containsKey(p.id));
        boolean online = c.main(() -> p.player().isOnline());
        boolean quitOk = shiftGone && online;
        // 근무 중 위치 보정으로 쌓인 텔레포트 응답을 처리해야 이동 입력이 다시 받아들여진다
        c.run(p::acknowledgeTeleport);
        c.ticks(2);
        double afterBefore = c.main(() -> p.player().getLocation().getX());
        c.run(() -> p.sendMove(1.0, 0));
        c.ticks(5);
        double afterMoved = c.main(() -> p.player().getLocation().getX()) - afterBefore;

        org.bukkit.event.HandlerList.unregisterAll(tracer);
        c.check("ROUTE-parttime-move", REFS, funded && started && freeMoved > 0.5 && stillWorking && noLeaveMessage
                        && drift < 0.05 && lookOk && repeatedOk && drift2 < 0.05 && quitOk,
                "텔레포트=" + trace + " 대조 이동량=" + freeMoved + " 근무 시작=" + started + " 이동 입력 후 근무 유지=" + stillWorking
                        + " 종료 문구 없음=" + noLeaveMessage + " 위치 고정 오차=" + drift + " 시점 입력 후 유지=" + lookOk
                        + " 연속 입력 후 유지=" + repeatedOk + "(오차 " + drift2 + ") 퇴근=" + quitOk + "(" + quit + ") 근무 종료=" + shiftGone + " 접속=" + online
                        + " (참고: 퇴근 후 이동량=" + afterMoved + ", 보정 텔레포트가 쌓인 가짜 접속은 이후 이동 입력을 받지 못해 판정에 쓰지 않는다)");
    }

    /**
     * 독립 QA(후보 4): 근무 중 점프·점프하며 걷기가 근무를 끝내지 않고, 자리(높이 포함)가 근무 시작 위치에 고정되는가 (CORE-17 회귀).
     * <ol>
     *   <li>입력 경로: 공중 높이와 착지 여부를 담은 이동 패킷을 서버 처리기에 넣는다. 서버가 실제로 받아들인 위로 향한 이동
     *       (PlayerMoveEvent)을 세어, 점프 입력이 처리된 뒤에도 근무가 유지되고 위치가 고정되는지 본다.</li>
     *   <li>판정 경로: 실제 클라이언트에서는 점프 중 보정 텔레포트의 출발 높이가 근무 자리와 달라 "같은 좌표 보정"으로
     *       걸러지지 않았다. 가짜 접속은 서버 위치가 근무 자리라 이 모양이 나오지 않으므로, 공중 → 근무 자리 텔레포트 이벤트를
     *       직접 발생시켜 근무가 유지되는지 본다.</li>
     *   <li>대조: 공중 → 자리에서 1블록 벗어난 곳으로 가는 텔레포트는 근무를 끝낸다 (판정이 무조건 통과하지 않는다).</li>
     * </ol>
     * 실제 키 입력·클라이언트 예측은 아니다.
     */
    private static void parttimeJump(Ctx c) throws Exception {
        var p = c.join("fc_jump");
        var free = c.join("fc_jump_free");
        for (var bot : new Bot[] {p, free}) {
            c.clearInventory(bot);
            c.run(() -> {
                var world = Bukkit.getWorlds().getFirst();
                int x = bot == p ? 20 : 26;
                bot.player().teleport(new Location(world, x + 0.5, world.getHighestBlockYAt(x, 34) + 1, 34.5));
                bot.player().setInvulnerable(true);
            });
        }
        c.ticks(10);
        double freeBefore = c.main(() -> free.player().getLocation().getY());
        c.run(() -> free.sendMove(0, 0.42, 0, false));
        c.ticks(2);
        double freeRose = c.main(() -> free.player().getLocation().getY()) - freeBefore;

        c.console("shktreasury deposit treasury 100000 runtime-parttime-jump");
        boolean funded = c.await(() -> c.coreScalar(TREASURY_SQL) >= 100000, T);
        c.run(p::take);
        c.console("shkjob start " + p.name + " store");
        boolean started = c.await(() -> p.saw("근무를 시작했습니다"), T);
        var map = (Map<?, ?>) shifts(c);
        var anchor = c.main(() -> p.player().getLocation().clone());

        // 1. 입력 경로: 서버가 받아들인 위로 향한 이동 수
        var upward = new java.util.concurrent.atomic.AtomicInteger();
        var counter = new org.bukkit.event.Listener() { };
        Bukkit.getPluginManager().registerEvent(org.bukkit.event.player.PlayerMoveEvent.class, counter,
                org.bukkit.event.EventPriority.LOWEST, (listener, event) -> {
                    var move = (org.bukkit.event.player.PlayerMoveEvent) event;
                    if (move.getPlayer().getUniqueId().equals(p.id) && move.getTo().getY() > move.getFrom().getY() + 0.1) {
                        upward.incrementAndGet();
                    }
                }, c.plugin);
        double[] arc = {0.42, 0.75, 1.17, 1.25, 0.75, 0.0};
        boolean inputOk = true;
        for (int jump = 0; jump < 4; jump++) {
            double step = jump < 2 ? 0 : 0.2;
            for (int i = 0; i < arc.length; i++) {
                double dy = arc[i];
                boolean ground = i == arc.length - 1;
                c.run(() -> p.sendMove(step, dy, step, ground));
                c.ticks(1);
            }
            inputOk &= c.main(() -> map.containsKey(p.id));
        }
        c.ticks(3);
        org.bukkit.event.HandlerList.unregisterAll(counter);
        double drift = c.main(() -> p.player().getLocation().distance(anchor));

        // 2. 판정 경로: 점프 정점(공중)에서 근무 자리로 되돌리는 보정 텔레포트
        boolean[] corrected = new boolean[3];
        double[] heights = {0.42, 1.25, 0.75};
        for (int i = 0; i < heights.length; i++) {
            double h = heights[i];
            int index = i;
            c.run(() -> {
                var air = anchor.clone().add(0.1, h, 0.1);
                Bukkit.getPluginManager().callEvent(new org.bukkit.event.player.PlayerTeleportEvent(p.player(), air,
                        anchor.clone(), org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.PLUGIN));
                corrected[index] = map.containsKey(p.id);
            });
        }
        c.ticks(2);
        boolean noLeaveMessage = !p.saw("근무 자리를 벗어나");

        // 3. 대조: 공중에서 근무 자리 밖(1블록 옆)으로 가는 텔레포트는 근무를 끝낸다
        c.run(() -> Bukkit.getPluginManager().callEvent(new org.bukkit.event.player.PlayerTeleportEvent(p.player(),
                anchor.clone().add(0, 1.0, 0), anchor.clone().add(1.0, 0, 0),
                org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.PLUGIN)));
        // 종료 문구는 ROUTE-parttime-flow가 실제 텔레포트로 검증한다. 여기서는 근무 기록이 지워졌는지로 판정한다.
        c.ticks(2);
        boolean shiftGone = c.main(() -> !map.containsKey(p.id));
        boolean leftMessage = p.saw("근무 자리를 벗어나");

        boolean correctionOk = corrected[0] && corrected[1] && corrected[2];
        c.check("ROUTE-parttime-jump", REFS, funded && started && freeRose > 0.3 && upward.get() > 0 && inputOk
                        && drift < 0.05 && correctionOk && noLeaveMessage && shiftGone,
                "대조 상승=" + freeRose + " 근무 시작=" + started + " 처리된 점프 이동=" + upward.get() + " 점프 입력 후 근무 유지="
                        + inputOk + " 위치 오차=" + drift + " 공중→자리 보정 후 유지=" + java.util.Arrays.toString(corrected)
                        + " 종료 문구 없음=" + noLeaveMessage + " 대조(자리 밖 텔레포트) 근무 종료=" + shiftGone
                        + " (참고: 대조 종료 문구 수신=" + leftMessage + ", 가짜 접속은 첫 보정 뒤 이동 입력을 더 받지 못해 처리된 점프 이동은 1회다)");
    }

    private static long wallet(Ctx c, Bot p) {
        return c.coreScalar("SELECT COALESCE((SELECT balance FROM credit_wallets WHERE player_uuid = ?), 0)", p.id.toString());
    }

    private static void credit(Ctx c) {
        var p = c.join("fc_credit");
        var own = c.command(p, "크레딧", "보유 크레딧", T);
        boolean zero = Ctx.has(own, "0 CD");
        // 일반 계정은 지급할 수 없다
        var denied = c.command(p, "shkcredit give " + p.name + " 999 사용자시도", null, 1500);
        boolean refused = wallet(c, p) == 0;
        c.console("shkcredit give " + p.name + " 500 route");
        boolean granted = c.await(() -> wallet(c, p) == 500, T);
        var shown = c.command(p, "크레딧", "보유 크레딧", T);
        boolean shows500 = Ctx.has(shown, "500 CD");
        // 잔액보다 많이 회수하면 거절되고 그대로다
        c.console("shkcredit take " + p.name + " 700 over");
        c.ticks(20);
        boolean overRejected = wallet(c, p) == 500;
        // 동시에 같은 금액을 두 번 회수해도 잔액(300)에서 한 번만 빠진다
        c.console("shkcredit take " + p.name + " 200 first");
        c.console("shkcredit take " + p.name + " 200 second");
        c.console("shkcredit take " + p.name + " 200 third");
        c.ticks(30);
        long left = wallet(c, p);
        boolean noNegative = left == 100 && wallet(c, p) >= 0;
        long entries = c.coreScalar("SELECT COUNT(*) FROM credit_entries WHERE player_uuid = ?", p.id.toString());
        c.check("ROUTE-credit-flow", REFS, zero && refused && granted && shows500 && overRejected && noNegative && entries >= 3,
                "초기 0 CD=" + zero + " 일반 계정 지급 거절=" + refused + " 지급 500=" + granted + " /크레딧 표시=" + shows500
                        + " 초과 회수 거절=" + overRejected + " 연속 회수 후 잔액=" + left + "(기대 100, 500→300→100→거절) 장부 " + entries + "건");
    }

    private static org.bukkit.event.player.PlayerInteractEvent rightClick(Bot p, boolean denied) {
        var event = new org.bukkit.event.player.PlayerInteractEvent(p.player(), org.bukkit.event.block.Action.RIGHT_CLICK_AIR,
                p.player().getInventory().getItemInMainHand(), null, org.bukkit.block.BlockFace.SELF,
                org.bukkit.inventory.EquipmentSlot.HAND);
        if (denied) {
            event.setUseItemInHand(org.bukkit.event.Event.Result.DENY); // 기절·보호 구역 등 다른 기능이 막은 경우
        }
        return event;
    }

    /**
     * 크레딧 카드: 우클릭 1번 = 카드 1장 소모 + CD 지급(동 카드 575), 장부 ref card:* 1건. 같은 틱에 두 번 눌러도 한 번만.
     * 다른 기능이 아이템 사용을 막으면(useItemInHand DENY) 쓰지 않는다 (QA L1).
     */
    private static void creditCard(Ctx c) {
        var p = c.join("fc_card");
        String id = p.id.toString();
        c.run(() -> p.player().getInventory().setItemInMainHand(Ctx.item("shktown:sponsor_card_copper", 3)));
        long before = wallet(c, p);
        // 막힌 사용: 그대로
        c.run(() -> Bukkit.getPluginManager().callEvent(rightClick(p, true)));
        c.ticks(20);
        boolean deniedIgnored = wallet(c, p) == before && c.main(() -> p.player().getInventory().getItemInMainHand().getAmount()) == 3;
        // 같은 틱 두 번: 두 번째는 처리 중이라 거절
        c.run(() -> {
            Bukkit.getPluginManager().callEvent(rightClick(p, false));
            Bukkit.getPluginManager().callEvent(rightClick(p, false));
        });
        boolean paid = c.await(() -> wallet(c, p) == before + 575, T);
        c.ticks(20);
        int left = c.main(() -> p.player().getInventory().getItemInMainHand().getAmount());
        long refs = c.coreScalar("SELECT COUNT(*) FROM credit_entries WHERE player_uuid = ? AND ref_key LIKE 'card:%'", id);
        long after = wallet(c, p);
        c.check("ROUTE-credit-card", "카드 1장 = CD 575, 장부 ref 1건, 같은 틱 중복 사용 1번만, 막힌 사용은 무시",
                deniedIgnored && paid && left == 2 && refs == 1 && after == before + 575,
                "막힘 무시=" + deniedIgnored + " 지급=" + paid + " CD " + before + "→" + after + " 남은 카드=" + left + "(기대 2) card ref="
                        + refs + "(기대 1)");
    }

    private static void gift(Ctx c) {
        var p = c.join("fc_gift");
        var other = c.join("fc_gift2");
        for (var bot : new Bot[] {p, other}) {
            c.clearInventory(bot);
        }
        c.console("shkgift give " + p.name + " " + LOG_E + " 10 0 route");
        boolean made = c.await(() -> c.coreScalar("SELECT COUNT(*) FROM gift_boxes WHERE target_uuid = ?", p.id.toString()) == 1, T);
        // 채팅 목록은 /선물함 목록 (인자 없는 /선물함은 화면, POL-060)
        var list = c.command(p, "선물함 목록", "받을 수 있는 선물", T);
        boolean listed = Ctx.has(list, "받을 수 있는 선물 1개");
        // 다른 사람은 받을 수 없다
        var theirs = c.commandAny(other, "선물함 모두받기", T, "받을 수 있는 선물이 없", "받았");
        boolean isolated = Ctx.has(theirs, "받을 수 있는 선물이 없") && c.count(other, LOG_E) == 0;
        // 정상 수령: 10개, 기록 1건
        var got = c.command(p, "선물함 모두받기", "받았", T);
        boolean claimed = Ctx.has(got, "선물 1개를 받았") && c.count(p, LOG_E) == 10;
        long claims = c.coreScalar("SELECT COUNT(*) FROM gift_claims WHERE player_uuid = ?", p.id.toString());
        // 이미 받은 선물은 다시 받을 수 없다
        var again = c.commandAny(p, "선물함 모두받기", T, "받을 수 있는 선물이 없", "이미 받은");
        boolean noRepeat = c.count(p, LOG_E) == 10 && c.coreScalar("SELECT COUNT(*) FROM gift_claims WHERE player_uuid = ?", p.id.toString()) == claims;

        // 같은 틱에 두 번 눌러도 한 번만 들어온다
        c.console("shkgift give " + p.name + " " + LOG_E + " 5 0 double");
        c.await(() -> c.coreScalar("SELECT COUNT(*) FROM gift_boxes WHERE target_uuid = ?", p.id.toString()) == 2, T);
        c.run(() -> {
            p.player().performCommand("선물함 모두받기");
            p.player().performCommand("선물함 모두받기");
        });
        c.ticks(40);
        boolean doubleOnce = c.count(p, LOG_E) == 15
                && c.coreScalar("SELECT COUNT(*) FROM gift_claims WHERE player_uuid = ?", p.id.toString()) == claims + 1;

        // 가방이 가득 차면 받지 못하고 선물은 남는다
        c.console("shkgift give " + p.name + " " + LOG_E + " 7 0 full");
        c.await(() -> c.coreScalar("SELECT COUNT(*) FROM gift_boxes WHERE target_uuid = ?", p.id.toString()) == 3, T);
        c.clearInventory(p);
        c.run(() -> {
            for (int i = 0; i < 36; i++) {
                p.player().getInventory().setItem(i, new ItemStack(Material.STONE, 64));
            }
        });
        var full = c.command(p, "선물함 모두받기", "공간이 부족", T);
        boolean kept = Ctx.has(full, "공간이 부족") && c.count(p, LOG_E) == 0
                && c.coreScalar("SELECT COUNT(*) FROM gift_claims WHERE player_uuid = ?", p.id.toString()) == claims + 1;
        c.clearInventory(p);
        var later = c.command(p, "선물함 모두받기", "받았", T);
        boolean afterRoom = Ctx.has(later, "선물 1개를 받았") && c.count(p, LOG_E) == 7;

        c.check("ROUTE-gift-flow", REFS, made && listed && isolated && claimed && claims == 1 && noRepeat && doubleOnce && kept && afterRoom,
                "등록=" + made + " 목록=" + listed + " 다른 계정 수령 불가=" + isolated + " 수령 10개=" + claimed + "(기록 " + claims
                        + ") 재수령 없음=" + noRepeat + " 이중 입력 1회=" + doubleOnce + " 가방 가득 시 보존=" + kept + " 비운 뒤 수령=" + afterRoom);
    }

    /** 선물함 화면 (POL-060): 아이콘 클릭 한 건 수령, 같은 틱 연타 1회, 화면에서 꺼내기·가방에서 넣기 차단, 처리 뒤 남은 선물로 다시 열림, 모두 받기 뒤 닫힘. */
    private static void giftGui(Ctx c) {
        var p = c.join("fc_gift_gui");
        c.clearInventory(p);
        String uid = p.id.toString();
        c.console("shkgift give " + p.name + " " + LOG_E + " 3 0 gui-a");
        c.console("shkgift give " + p.name + " " + LOG_E + " 4 0 gui-b");
        boolean made = c.await(() -> c.coreScalar("SELECT COUNT(*) FROM gift_boxes WHERE target_uuid = ?", uid) == 2, T);
        c.run(() -> p.player().performCommand("선물함"));
        boolean opened = c.await(() -> c.main(() -> {
            var top = p.player().getOpenInventory().getTopInventory();
            return top.getSize() == 54 && top.getItem(0) != null && top.getItem(1) != null && top.getItem(2) == null
                    && top.getItem(49) != null;
        }), T);
        // 아이콘을 꺼내거나 가방 물건을 Shift로 올리는 조작은 모두 취소된다 (실제 아이템 생성·이동 없음)
        boolean takeBlocked = WorkbenchPhases.click(c, p, 0, ClickType.SHIFT_LEFT, InventoryAction.MOVE_TO_OTHER_INVENTORY, -1);
        c.run(() -> p.player().getInventory().setItem(9, new ItemStack(Material.STONE, 1)));
        boolean putBlocked = WorkbenchPhases.click(c, p, 54, ClickType.SHIFT_LEFT, InventoryAction.MOVE_TO_OTHER_INVENTORY, -1);
        c.ticks(20);
        // Shift 클릭은 수령하지 않는다: 기록 0건, 화면 유지
        boolean noIconTaken = c.count(p, LOG_E) == 0
                && c.coreScalar("SELECT COUNT(*) FROM gift_claims WHERE player_uuid = ?", uid) == 0
                && c.main(() -> p.player().getOpenInventory().getTopInventory().getSize() == 54);
        c.clearInventory(p);
        // 같은 틱에 첫 칸을 두 번 누른다: 한 건만 받는다
        c.run(() -> {
            for (int i = 0; i < 2; i++) {
                var view = p.player().getOpenInventory();
                Bukkit.getPluginManager().callEvent(new org.bukkit.event.inventory.InventoryClickEvent(view,
                        org.bukkit.event.inventory.InventoryType.SlotType.CONTAINER, 0, ClickType.LEFT, InventoryAction.PICKUP_ALL));
            }
        });
        boolean one = c.await(() -> c.coreScalar("SELECT COUNT(*) FROM gift_claims WHERE player_uuid = ?", uid) == 1, T);
        c.ticks(40);
        int afterOne = c.count(p, LOG_E);
        boolean onlyOne = one && (afterOne == 3 || afterOne == 4)
                && c.coreScalar("SELECT COUNT(*) FROM gift_claims WHERE player_uuid = ?", uid) == 1;
        // 처리 뒤 남은 선물 1건으로 화면이 다시 열린다
        boolean reopened = c.await(() -> c.main(() -> {
            var top = p.player().getOpenInventory().getTopInventory();
            return top.getSize() == 54 && top.getItem(0) != null && top.getItem(1) == null;
        }), T);
        // 모두 받기: 나머지를 받고, 남은 선물이 없으니 화면이 닫힌다
        WorkbenchPhases.click(c, p, 49, ClickType.LEFT, InventoryAction.PICKUP_ALL, -1);
        boolean all = c.await(() -> c.count(p, LOG_E) == 7, T);
        c.ticks(40);
        boolean closed = c.main(() -> p.player().getOpenInventory().getTopInventory().getSize() != 54);
        long claims = c.coreScalar("SELECT COUNT(*) FROM gift_claims WHERE player_uuid = ?", uid);
        c.check("ROUTE-gift-gui", REFS + " POL-060", made && opened && takeBlocked && putBlocked && noIconTaken && onlyOne
                        && reopened && all && closed && claims == 2,
                "등록=" + made + " 화면=" + opened + " 꺼내기 취소=" + takeBlocked + " 넣기 취소=" + putBlocked
                        + " Shift 수령 없음·화면 유지=" + noIconTaken + " 연타 1건=" + onlyOne + "(" + afterOne + "개) 다시 열림=" + reopened
                        + " 모두 받기 7개=" + all + " 닫힘=" + closed + " 기록 " + claims + "건(기대 2)");
    }

    /**
     * 선물함 쪽 넘김 (45개 초과): 1쪽 45칸 + ▶, ▶를 누르면 2쪽, 2쪽 칸은 그 쪽의 선물 ID로 수령,
     * 마지막 쪽이 비면 앞쪽으로 당겨 다시 연다, 모두 받기는 쪽과 관계없이 전부.
     */
    private static void giftPages(Ctx c) {
        var p = c.join("fc_gift_pages");
        c.clearInventory(p);
        String uid = p.id.toString();
        for (int i = 1; i <= 46; i++) {
            c.console("shkgift give " + p.name + " " + LOG_E + " 1 0 page-" + i);
        }
        boolean made = c.await(() -> c.coreScalar("SELECT COUNT(*) FROM gift_boxes WHERE target_uuid = ?", uid) == 46, T);
        long last = c.coreScalar("SELECT MAX(gift_id) FROM gift_boxes WHERE target_uuid = ?", uid);
        c.run(() -> p.player().performCommand("선물함"));
        boolean first = c.await(() -> c.main(() -> {
            var top = p.player().getOpenInventory().getTopInventory();
            return top.getSize() == 54 && top.getItem(44) != null && top.getItem(47) != null
                    && top.getItem(47).getType() == Material.ARROW && top.getItem(45).getType() != Material.ARROW;
        }), T);
        WorkbenchPhases.click(c, p, 47, ClickType.LEFT, InventoryAction.PICKUP_ALL, -1);
        boolean second = c.await(() -> c.main(() -> {
            var top = p.player().getOpenInventory().getTopInventory();
            return top.getSize() == 54 && top.getItem(0) != null && top.getItem(1) == null
                    && top.getItem(45).getType() == Material.ARROW && top.getItem(47).getType() != Material.ARROW;
        }), T);
        boolean noClaimByPaging = c.coreScalar("SELECT COUNT(*) FROM gift_claims WHERE player_uuid = ?", uid) == 0;
        // 2쪽 첫 칸 = 46번째 선물 (1쪽 첫 칸이 아니다)
        WorkbenchPhases.click(c, p, 0, ClickType.LEFT, InventoryAction.PICKUP_ALL, -1);
        boolean rightGift = c.await(() -> c.coreScalar("SELECT COUNT(*) FROM gift_claims WHERE player_uuid = ? AND gift_id = ?", uid, last) == 1, T)
                && c.coreScalar("SELECT COUNT(*) FROM gift_claims WHERE player_uuid = ?", uid) == 1;
        // 2쪽이 비었으니 1쪽으로 다시 열린다 (45개, ▶ 없음)
        boolean pulledBack = c.await(() -> c.main(() -> {
            var top = p.player().getOpenInventory().getTopInventory();
            return top.getSize() == 54 && top.getItem(44) != null && top.getItem(47).getType() != Material.ARROW;
        }), T);
        WorkbenchPhases.click(c, p, 49, ClickType.LEFT, InventoryAction.PICKUP_ALL, -1);
        boolean all = c.await(() -> c.count(p, LOG_E) == 46, T);
        long claims = c.coreScalar("SELECT COUNT(*) FROM gift_claims WHERE player_uuid = ?", uid);
        c.check("ROUTE-gift-pages", REFS + " POL-060", made && first && second && noClaimByPaging && rightGift && pulledBack && all && claims == 46,
                "등록 46=" + made + " 1쪽 45칸·▶=" + first + " 2쪽 1칸·◀=" + second + " 쪽 넘김은 수령 없음=" + noClaimByPaging
                        + " 2쪽 칸=46번째 선물=" + rightGift + " 빈 쪽→1쪽=" + pulledBack + " 모두 받기 46개=" + all + " 기록 " + claims + "건");
    }

    /**
     * QA S-1①: 창고를 열고 가방의 원목 10개를 창고로 옮긴 직후(저장 예약 10틱 전) 접속을 끊는다. 다시 접속해 창고를 열면
     * 창고 + 가방 합계가 정확히 10이어야 한다 (복제·유실 없음).
     */
    private static void storageQuit(Ctx c) {
        String name = "st_quit";
        var p = c.join(name);
        c.clearInventory(p);
        String uid = p.id.toString();
        c.console("shkstorage grant " + name + " plaza 1");
        boolean granted = c.await(() -> c.coreScalar("SELECT COUNT(*) FROM storage_boxes WHERE player_uuid = ? AND site_id = 'plaza'", uid) == 1, T);
        c.run(() -> p.player().getInventory().setItem(0, Ctx.item(LOG_E, 10)));
        c.console("shkstorage open " + name + " plaza");
        boolean opened = c.await(() -> c.main(() -> p.player().getOpenInventory().getTopInventory().getSize() == 9), T);
        // 실제 클라이언트의 Shift 이동과 같은 결과를 만든다: 같은 틱에 가방 → 창고로 옮기고 클릭 이벤트를 알린다 (저장 예약)
        c.run(() -> {
            var view = p.player().getOpenInventory();
            view.getTopInventory().setItem(0, p.player().getInventory().getItem(0));
            p.player().getInventory().setItem(0, null);
            Bukkit.getPluginManager().callEvent(new org.bukkit.event.inventory.InventoryClickEvent(view,
                    org.bukkit.event.inventory.InventoryType.SlotType.CONTAINER, 0, ClickType.LEFT, InventoryAction.PLACE_ALL));
        });
        c.run(p::quit);
        c.ticks(40);
        var again = c.join(name);
        c.console("shkstorage open " + name + " plaza");
        boolean reopened = c.await(() -> c.main(() -> again.player().getOpenInventory().getTopInventory().getSize() == 9), T);
        int inBox = c.main(() -> {
            int total = 0;
            for (var stack : again.player().getOpenInventory().getTopInventory().getContents()) {
                if (stack != null && !stack.isEmpty()) {
                    var key = net.momirealms.craftengine.bukkit.api.CraftEngineItems.getCustomItemId(stack);
                    if (key != null && key.toString().equals(LOG_E)) {
                        total += stack.getAmount();
                    }
                }
            }
            return total;
        });
        int inBag = c.count(again, LOG_E);
        c.run(() -> again.player().closeInventory());
        c.check("ST-quit-sum", "창고 접속 종료 안전 (QA S-1)", granted && opened && reopened && inBox + inBag == 10,
                "지급=" + granted + " 열림=" + opened + " 재접속 열림=" + reopened + " 창고 " + inBox + " + 가방 " + inBag
                        + " = " + (inBox + inBag) + " (기대 10, 복제·유실 없음)");
        c.run(again::quit);
    }
}
