package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.Phases.MINING;
import static kr.shkworld.shktown.runtimetests.Phases.T;
import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.LOG_E;
import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.LUMBER_E;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import kr.shkworld.shktown.runtimetests.Ctx.Status;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 알파 전 부하 측정 (QA.md 3-2, L-1~L-3). 단계 {@code load}, 인원은 probe.properties {@code load.players}(기본 10),
 * 반복은 {@code load.rounds}(기본 5). 판정 기준(평균 MSPT ≤ 50ms, 최대 틱 ≤ 250ms, 실패·중복·불일치 0)은 QA가 확정하며,
 * 이 단계는 수치와 정합성을 기록한다. 정합성(중복 지급·잔액 불일치)은 FAIL, 시간 수치는 결과 detail에만 남긴다.
 * <ul>
 *   <li>L-1: 메인 스레드에서 Vault를 부르는 경로를 같은 틱에 모든 봇이 반복한다 (CORE.md 2-D).
 *       이 단계 환경(shop-stock 구성)에서 가능한 4곳: 도구 구매, 교환 현금, 납품 현금, 편의점 매입.
 *       작업대 이용료·농지 증서·도축 입장권·알바 급여는 콘텐츠 설정이 필요해 별도 단계 load-workbench·load-farming·
 *       load-slaughter·load-facility에서 잰다({@link #content}).</li>
 *   <li>L-2: 승급(비동기 출금)·일일 납품·{@code shkshoptrade} 판매를 같은 틱에 호출한다.</li>
 *   <li>L-3: 동시 채집(H3)을 N명으로 늘린다.</li>
 * </ul>
 * 알파 직전 보강(T-CORE-005, POL-076)은 {@link LoadAlphaPhases}가 맡는다: load-idle(L-0 대기 기준선·기동 시간),
 * load-transit(바로 이동하는 버스 요금), load-service(수리비·치료비·전당포 대리 감정·시청 주문). 같은 Ledger·TickMeter를 쓴다.
 * 잔액 대조: 봇마다 "실제 잔액 변화"와 "Core 기록·아이템 증거로 계산한 기대 변화"를 비교하고, 전체 합계도 함께 비교한다.
 */
final class LoadPhases {
    private static final String REFS = "QA.md 3-2 부하, ECONOMY-RISK-009";
    private static final int TOOL_PRICE = 50;
    private static final int DELIVERY_PAY = 30_000;
    private static final int PROMOTION_COST = 50_000;

    private LoadPhases() {}

    static String run(Ctx c) throws Exception {
        int rounds = Integer.parseInt(c.cfg.getProperty("load.rounds", "5").trim());
        for (var token : c.cfg.getProperty("load.players", "10").split(",")) {
            int n = Integer.parseInt(token.trim());
            var bots = prepare(c, n);
            l1(c, bots, rounds);
            l1Storage(c, bots, rounds);
            l2(c, bots);
            l3(c, bots);
        }
        c.record("L-1-other-paths", REFS, Status.UNVERIFIED,
                "작업대 이용료·농지 증서·도축 입장권·알바 급여는 load-workbench·load-farming·load-slaughter·load-facility 단계에서, "
                        + "교통 요금·수리비·치료비·전당포 대리 감정·시청 주문은 load-transit·load-service 단계에서, "
                        + "대기 기준선(L-0)과 기동 시간은 load-idle 단계에서 잰다");
        LoadAlphaPhases.bootTime(c);
        return "stop";
    }

    // ---------- 측정 도구 ----------

    /**
     * 서버 틱 시간(ms)을 모은다. Paper ServerTickEndEvent. {@link #recording}을 끄면 그 사이 틱은 모으지 않는다
     * (load-transit·load-service는 준비 구간을 빼고 "같은 틱 실행~정산" 구간만 잰다).
     */
    static final class TickMeter implements Listener {
        private final List<Double> ticks = new ArrayList<>();
        private volatile boolean recording = true;

        @EventHandler
        public void onTickEnd(ServerTickEndEvent event) {
            if (recording) {
                ticks.add(event.getTickDuration());
            }
        }

        void recording(boolean on) {
            recording = on;
        }

        static TickMeter start(Ctx c) {
            var meter = new TickMeter();
            c.run(() -> Bukkit.getPluginManager().registerEvents(meter, c.plugin));
            return meter;
        }

        String stop(Ctx c) {
            c.run(() -> HandlerList.unregisterAll(this));
            var copy = c.main(() -> new ArrayList<>(ticks));
            double avg = copy.stream().mapToDouble(Double::doubleValue).average().orElse(0);
            double max = copy.stream().mapToDouble(Double::doubleValue).max().orElse(0);
            long over50 = copy.stream().filter(t -> t > 50).count();
            // avgMspt·maxTick은 QA 판정(평균 ≤ 50ms, 최대 ≤ 250ms)이 기계로 읽는 형식이다. 이름·형식을 바꾸지 않는다.
            return String.format(java.util.Locale.ROOT, "틱 %d개 50ms 초과 %d틱, avgMspt=%.2f, maxTick=%.2f", copy.size(), over50, avg, max);
        }
    }

    /** 봇별 실제 잔액 변화와 기대 변화(Core 기록·아이템 증거)를 비교한다. */
    static final class Ledger {
        final Map<UUID, Double> before = new LinkedHashMap<>();
        final Map<UUID, Long> expected = new LinkedHashMap<>();

        void begin(Ctx c, List<Bot> bots) {
            for (var bot : bots) {
                before.put(bot.id, c.balance(bot));
                expected.put(bot.id, 0L);
            }
        }

        void add(Bot bot, long amount) {
            expected.merge(bot.id, amount, Long::sum);
        }

        /** "합계 실제 Δ=…, 기대 Δ=…, 불일치 […]"와 불일치 여부. */
        Map.Entry<Boolean, String> settle(Ctx c, List<Bot> bots) {
            double actualSum = 0;
            long expectedSum = 0;
            var mismatches = new ArrayList<String>();
            for (var bot : bots) {
                double delta = c.balance(bot) - before.get(bot.id);
                long want = expected.get(bot.id);
                actualSum += delta;
                expectedSum += want;
                if (Math.abs(delta - want) > 0.001) {
                    mismatches.add(bot.id + " 실제 " + (long) delta + " 기대 " + want);
                }
            }
            String text = String.format("잔액 합계 실제 Δ=%.0f 기대 Δ=%d 불일치 %d건%s", actualSum, expectedSum, mismatches.size(),
                    mismatches.isEmpty() ? "" : " " + mismatches);
            return Map.entry(mismatches.isEmpty() && Math.abs(actualSum - expectedSum) < 0.001, text);
        }
    }

    // ---------- 준비 ----------

    static List<Bot> prepare(Ctx c, int n) {
        var bots = new ArrayList<Bot>();
        for (int i = 0; i < n; i++) {
            var bot = c.join("ld" + n + "_" + i);
            c.console("shktown-tutorial-complete " + bot.id);
            bots.add(bot);
        }
        boolean licensed = true;
        for (var bot : bots) {
            licensed &= c.await(() -> c.coreScalar("SELECT COUNT(*) FROM life_license_progress WHERE player_uuid = ?",
                    bot.id.toString()) == 3, T);
        }
        c.check("L-" + n + "-setup", REFS, licensed, n + "명 접속·생활 라이센스 지급=" + licensed);
        return bots;
    }

    // ---------- L-1 ----------

    private static void l1(Ctx c, List<Bot> bots, int rounds) {
        int n = bots.size();
        c.scenario("L-1-vault-same-tick-" + n, REFS, () -> {
            var ledger = new Ledger();
            for (var bot : bots) {
                c.clearInventory(bot);
                c.setBalance(bot, 100_000);
                Phases.clearDeliveries(c, bot);
            }
            ledger.begin(c, bots);
            int attempts = 0;
            int failures = 0;
            var sample = new ArrayList<String>();
            var meter = TickMeter.start(c);
            long started = System.nanoTime();
            for (int round = 0; round < rounds; round++) {
                for (var bot : bots) {
                    c.clearInventory(bot);
                    Phases.clearDeliveries(c, bot);
                    // 편의점 매입은 가방 0번 칸(화면 raw 36)을 고른다. 다른 재료보다 먼저 넣어야 덮어쓰지 않는다(114220: 유황이 덮여 교환 실패)
                    c.run(() -> bot.player().getInventory().setItem(0, Ctx.item(LOG_E, 10)));
                    c.give(bot, MINING.exMoneyItem(), MINING.exMoneyAmount());
                    c.give(bot, MINING.m1(), 30);
                    c.console("shkstore sell " + bot.name);
                }
                c.await(() -> bots.stream().allMatch(b -> c.main(() ->
                        b.player().getOpenInventory().getTopInventory().getSize() == 9)), T);
                for (var bot : bots) {
                    c.run(bot::take);
                }
                // 한 플레이어의 직업 명령은 처리 중 잠금(ECONOMY-AC-008)이 있어 같은 틱의 두 번째 명령을 거절한다(114627 확인).
                // 그래서 경로마다 "모든 봇이 같은 틱에" 실행하고, 잠금이 풀리도록 경로 사이를 띄운다.
                for (var command : List.of(MINING.name() + " " + MINING.toolBuy(), MINING.name() + "교환 " + MINING.exMoney(),
                        MINING.name() + "납품 " + MINING.t1())) {
                    c.run(() -> bots.forEach(bot -> bot.player().performCommand(command)));
                    c.ticks(30);
                }
                c.run(() -> {
                    for (var bot : bots) {
                        var view = bot.player().getOpenInventory();
                        for (int raw : new int[] {36, 4}) {
                            Bukkit.getPluginManager().callEvent(new InventoryClickEvent(view,
                                    raw < 9 ? InventoryType.SlotType.CONTAINER : InventoryType.SlotType.QUICKBAR, raw,
                                    ClickType.LEFT, InventoryAction.PICKUP_ALL));
                        }
                    }
                });
                c.ticks(20);
                if (round == 0) {
                    sample.addAll(c.main(bots.getFirst()::take));
                }
                for (var bot : bots) {
                    attempts += 4;
                    int tools = c.count(bot, MINING.tool());
                    boolean exchanged = c.count(bot, MINING.exMoneyItem()) == 0;
                    long delivered = Phases.deliveryRows(c, bot, MINING.license(), MINING.t1());
                    int sold = 10 - c.count(bot, LOG_E);
                    failures += (tools == 1 ? 0 : 1) + (exchanged ? 0 : 1) + (delivered == 1 ? 0 : 1) + (sold == 10 ? 0 : 1);
                    ledger.add(bot, -(long) TOOL_PRICE * tools + (exchanged ? MINING.exMoneyReward() : 0)
                            + DELIVERY_PAY * delivered + sold);
                    c.run(() -> bot.player().closeInventory());
                }
            }
            long millis = (System.nanoTime() - started) / 1_000_000;
            String ticks = meter.stop(c);
            var settled = ledger.settle(c, bots);
            c.check("L-1-vault-same-tick-" + n, REFS, settled.getKey(),
                    String.format("%d명 × %d회, 시도 %d 실패 %d, %dms, %s, %s, 첫 봇 1회차 응답=%s", n, rounds, attempts, failures,
                            millis, ticks, settled.getValue(), sample));
        });
    }

    // ---------- L-1 창고 연속 이동 (D-005 비용 비교) ----------

    /**
     * 모든 봇이 창고를 열고 같은 틱에 가방 → 창고, 다음 틱에 창고 → 가방을 반복한다(현재 방식 A: 10틱 뒤 묶어 저장).
     * 선택지 B·D(이동마다 즉시 저장)의 메인 스레드 비용은 "N명 saveData를 한 틱에" 실행한 시간으로 함께 잰다
     * (B·D의 이동 1회 = saveData 1회 + 비동기 DB 저장 1회). 끝에 봇마다 창고+가방 = 10을 확인한다.
     */
    private static void l1Storage(Ctx c, List<Bot> bots, int rounds) {
        int n = bots.size();
        c.scenario("L-1-storage-moves-" + n, REFS + ", D-005", () -> {
            for (var bot : bots) {
                c.clearInventory(bot);
                c.console("shkstorage grant " + bot.name + " plaza 1");
            }
            for (var bot : bots) {
                c.await(() -> c.coreScalar("SELECT COUNT(*) FROM storage_boxes WHERE player_uuid = ? AND site_id = 'plaza'",
                        bot.id.toString()) == 1, T);
                c.run(() -> bot.player().getInventory().setItem(0, Ctx.item(LOG_E, 10)));
                c.console("shkstorage open " + bot.name + " plaza");
            }
            boolean opened = c.await(() -> bots.stream().allMatch(b -> c.main(() ->
                    b.player().getOpenInventory().getTopInventory().getSize() == 9)), T);
            int moves = rounds * 10;
            var meter = TickMeter.start(c);
            for (int i = 0; i < moves; i++) {
                boolean toBox = i % 2 == 0;
                c.run(() -> {
                    for (var bot : bots) {
                        var view = bot.player().getOpenInventory();
                        var bag = bot.player().getInventory();
                        if (toBox) {
                            view.getTopInventory().setItem(0, bag.getItem(0));
                            bag.setItem(0, null);
                        } else {
                            bag.setItem(0, view.getTopInventory().getItem(0));
                            view.getTopInventory().setItem(0, null);
                        }
                        Bukkit.getPluginManager().callEvent(new InventoryClickEvent(view, InventoryType.SlotType.CONTAINER, 0,
                                ClickType.LEFT, toBox ? InventoryAction.PLACE_ALL : InventoryAction.PICKUP_ALL));
                    }
                });
                c.ticks(1);
            }
            c.ticks(20); // 마지막 저장 예약(10틱)이 끝나도록
            String ticks = meter.stop(c);
            // B·D 비용 추정: 이동 1회마다 생기는 동기 saveData를 N명이 한 틱에
            long saveNanos = c.main(() -> {
                long start = System.nanoTime();
                bots.forEach(bot -> bot.player().saveData());
                return System.nanoTime() - start;
            });
            var bad = new ArrayList<String>();
            for (var bot : bots) {
                int inBox = c.main(() -> {
                    var stack = bot.player().getOpenInventory().getTopInventory().getItem(0);
                    return stack == null ? 0 : stack.getAmount();
                });
                int sum = inBox + c.count(bot, LOG_E);
                if (sum != 10) {
                    bad.add(bot.id + " 창고 " + inBox + " + 가방 " + c.count(bot, LOG_E));
                }
                c.run(() -> bot.player().closeInventory());
            }
            c.check("L-1-storage-moves-" + n, REFS + ", D-005", opened && bad.isEmpty(),
                    String.format("%d명 × 이동 %d회(양방향 번갈아, 현재 방식 A), %s, 합계 불일치 %d건%s, "
                                    + "B·D 추정: %d명 saveData 한 틱 %.2fms(이동마다 발생)", n, moves, ticks, bad.size(),
                            bad.isEmpty() ? "" : " " + bad, n, saveNanos / 1e6));
        });
    }

    // ---------- L-2 ----------

    private static void l2(Ctx c, List<Bot> bots) {
        int n = bots.size();
        c.scenario("L-2-mixed-same-tick-" + n, REFS, () -> {
            for (var bot : bots) {
                c.clearInventory(bot);
                Phases.clearDeliveries(c, bot);
                Phases.setGrade(c, bot, MINING.license(), 9, 2500);
                c.give(bot, MINING.m1(), 50); // 승급 20 + 납품 30
                c.give(bot, LUMBER_E, 1);
                c.setBalance(bot, 60_000);
            }
            var confirmed = new LinkedHashMap<UUID, Long>();
            for (var bot : bots) {
                confirmed.put(bot.id, Phases.txCount(c, bot, MINING.license(), "CONFIRMED"));
            }
            var ledger = new Ledger();
            ledger.begin(c, bots);
            var meter = TickMeter.start(c);
            long started = System.nanoTime();
            // 같은 틱에 봇을 셋으로 나눠 승급(비동기 출금)·납품·상점 판매를 섞는다. 한 플레이어 안의 동시 명령은 처리 중 잠금이 막는다.
            c.run(() -> {
                for (int i = 0; i < bots.size(); i++) {
                    var bot = bots.get(i);
                    switch (i % 3) {
                        case 0 -> bot.player().performCommand(MINING.name() + "승급");
                        case 1 -> bot.player().performCommand(MINING.name() + "납품 " + MINING.t1());
                        default -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(),
                                "shkshoptrade " + bot.name + " sell shk_woodworking A 1");
                    }
                }
            });
            // 승급 출금은 비동기다: 모두 확정되거나 취소될 때까지 기다린다
            c.await(() -> java.util.stream.IntStream.range(0, bots.size()).filter(i -> i % 3 == 0).mapToObj(bots::get)
                    .allMatch(b -> Phases.grade(c, b, MINING.license()) == 8
                            || Phases.txCount(c, b, MINING.license(), "CANCELLED") > 0), 120_000);
            c.ticks(40);
            long millis = (System.nanoTime() - started) / 1_000_000;
            String ticks = meter.stop(c);
            int failures = 0;
            int duplicates = 0;
            for (int i = 0; i < bots.size(); i++) {
                var bot = bots.get(i);
                int role = i % 3;
                long promoted = Phases.txCount(c, bot, MINING.license(), "CONFIRMED") - confirmed.get(bot.id);
                long delivered = Phases.deliveryRows(c, bot, MINING.license(), MINING.t1());
                String state = WorkbenchPhases.ph(c, bot, "shkshop_result_state");
                long shopMoney = parseMoney(WorkbenchPhases.ph(c, bot, "shkshop_result_money"));
                boolean shopSold = c.count(bot, LUMBER_E) == 0;
                duplicates += promoted > 1 ? 1 : 0;
                failures += switch (role) {
                    case 0 -> promoted == 1 ? 0 : 1;
                    case 1 -> delivered == 1 ? 0 : 1;
                    default -> shopSold ? 0 : 1;
                };
                // 맡지 않은 경로가 일어났으면 중복·오동작이다
                duplicates += (role != 0 && promoted > 0 ? 1 : 0) + (role != 1 && delivered > 0 ? 1 : 0);
                ledger.add(bot, -PROMOTION_COST * promoted + DELIVERY_PAY * delivered + (shopSold ? shopMoney : 0));
                if (!shopSold) {
                    c.plugin.getLogger().info("[RT] L-2 상점 판매 안 됨 " + bot.name + " 상태=" + state);
                }
            }
            var settled = ledger.settle(c, bots);
            c.check("L-2-mixed-same-tick-" + n, REFS, settled.getKey() && duplicates == 0,
                    String.format("%d명(승급·납품·상점 판매를 셋으로 나눔), 시도 %d 실패 %d 중복·오동작 %d, %dms, %s, %s", n, n, failures, duplicates, millis,
                            ticks, settled.getValue()));
        });
    }

    private static long parseMoney(String text) {
        var digits = text.replaceAll("[^0-9.]", "");
        if (digits.isEmpty()) {
            return 0;
        }
        return Math.round(Double.parseDouble(digits));
    }

    // ---------- L-3 ----------

    private static void l3(Ctx c, List<Bot> used) {
        int n = used.size();
        c.scenario("L-3-concurrent-harvest-" + n, REFS + ", RESOURCE-NODE-AC-007", () -> {
            // L-1·L-2를 거친 봇으로는 0/10이 반복됐다(115846·120425, 원인 미확인). main의 H3과 같게 새 봇을 쓴다.
            var bots = new ArrayList<Bot>();
            for (int i = 0; i < n; i++) {
                var bot = c.join("lh" + n + "_" + i);
                c.console("shktown-tutorial-complete " + bot.id);
                bots.add(bot);
            }
            for (var bot : bots) {
                c.await(() -> c.coreScalar("SELECT COUNT(*) FROM player_licenses WHERE player_uuid = ?",
                        bot.id.toString()) == 3, T);
            }
            var world = Bukkit.getWorlds().getFirst();
            var sites = new ArrayList<Location>();
            for (int i = 0; i < n; i++) {
                var s = Phases.nodeSite(c, world, 100.5 + (i % 10) * 6, 100.5 + (i / 10) * 6);
                c.run(() -> Phases.nodesAt(s).forEach(org.bukkit.entity.Entity::remove));
                sites.add(s);
            }
            for (var bot : bots) {
                c.clearInventory(bot);
            }
            // 플레이어가 없는 청크에 만든 노드는 곧 언로드되어 찾지 못한다(114220에서 0/10). 봇을 먼저 자리로 보낸다.
            // 노드를 만든 뒤 한 번 더 보낸다(H3와 같은 순서: 노드가 있는 상태에서 시선을 맞춘다, 115846에서 0/10).
            Runnable place = () -> {
                for (int i = 0; i < n; i++) {
                    var s = sites.get(i);
                    var player = bots.get(i).player();
                    var eye = new Location(s.getWorld(), s.getX() - 2, s.getY(), s.getZ());
                    eye.setDirection(s.clone().add(0, 0.4, 0).toVector().subtract(eye.clone().add(0, 1.62, 0).toVector()));
                    player.teleport(eye);
                    player.getInventory().setItemInMainHand(Ctx.item(MINING.tool(), 1));
                }
            };
            c.run(place);
            c.ticks(20);
            int spawned = 0;
            for (var s : sites) {
                spawned += Phases.spawnNode(c, s) != null ? 1 : 0;
            }
            c.run(place);
            c.ticks(5);
            c.run(() -> bots.forEach(Bot::take));
            var target = c.main(() -> {
                var player = bots.getFirst().player();
                var hit = player.getTargetEntity(5);
                var at = player.getLocation();
                var nodes = Phases.nodesAt(sites.getFirst());
                return (hit == null ? "없음" : hit.getType() + " " + hit.getScoreboardTags())
                        + String.format(" 봇위치=%.1f,%.1f,%.1f 자리=%.1f,%.1f,%.1f 노드=%s 열린화면=%s 손=%s", at.getX(), at.getY(),
                        at.getZ(), sites.getFirst().getX(), sites.getFirst().getY(), sites.getFirst().getZ(),
                        nodes.stream().map(e -> String.format("%.1f,%.1f,%.1f", e.getX(), e.getY(), e.getZ())).toList(),
                        player.getOpenInventory().getType(), player.getInventory().getItemInMainHand().getType());
            });
            var meter = TickMeter.start(c);
            long start = System.nanoTime();
            c.run(() -> bots.forEach(Bot::startUsingMainHand));
            c.await(() -> bots.stream().allMatch(b -> Ctx.count(b.player(), MINING.m1()) > 0), 60_000);
            long elapsed = (System.nanoTime() - start) / 1_000_000;
            int done = c.main(() -> (int) bots.stream().filter(b -> Ctx.count(b.player(), MINING.m1()) > 0).count());
            String ticks = meter.stop(c);
            c.run(() -> bots.forEach(Bot::stopUsing));
            var said = c.main(bots.getFirst()::take);
            c.check("L-3-concurrent-harvest-" + n, REFS + ", RESOURCE-NODE-AC-007", done == n,
                    String.format("%d명 동시 채집 성공 %d/%d (노드 %d), 완료까지 %dms, %s, 첫 봇 시선=%s 받은 문구=%s", n, done, n,
                            spawned, elapsed, ticks, target, said));
        });
    }

    // ---------- L-1 콘텐츠 전용 경로 (QA.md 3-2 나머지 4경로) ----------
    // 콘텐츠마다 샌드박스 설정이 필요해 단계를 나눈다: load-workbench(이용료), load-farming(농지 서류),
    // load-slaughter(도축 입장권), load-facility(알바 급여). 실행기가 해당 콘텐츠 단계와 같은 설정을 깐다.

    static String content(Ctx c) throws Exception {
        int rounds = Integer.parseInt(c.cfg.getProperty("load.rounds", "5").trim());
        for (var token : c.cfg.getProperty("load.players", "10").split(",")) {
            int n = Integer.parseInt(token.trim());
            switch (c.phase) {
                case "load-workbench" -> workbenchFee(c, n, rounds);
                case "load-farming" -> farmingDeed(c, n, rounds);
                case "load-slaughter" -> slaughterTicket(c, n, rounds);
                case "load-facility" -> partTimePay(c, n, rounds);
                default -> throw new IllegalArgumentException("알 수 없는 단계: " + c.phase);
            }
        }
        return "stop";
    }

    /** 모든 봇이 같은 틱에 명령을 실행한다. */
    static void sameTick(Ctx c, List<Bot> bots, String command) {
        c.run(() -> bots.forEach(bot -> bot.player().performCommand(command)));
    }

    /** 작업대는 봇 단위(재료 소진까지 연속 생산), 나머지는 봇×회 단위로 실패를 센다. */
    static String summary(int n, int rounds, int failures, long millis, String ticks, String ledger) {
        return String.format("%d명 × %d회, 실패 %d, %dms, %s, %s", n, rounds, failures, millis, ticks, ledger);
    }

    /** 영수증 경로(economy_transactions)로 확정된 거래 수. 직접 Vault 결제 경로면 늘지 않는다. */
    private static long confirmed(Ctx c, Bot bot) {
        return c.coreScalar("SELECT COUNT(*) FROM economy_transactions WHERE player_uuid = ? AND state = 'CONFIRMED'",
                bot.id.toString());
    }

    /**
     * 아이템별 확정 거래 대조. 영수증 경로가 켜져 있으면 봇마다 확정 거래 수 = 받은 아이템 수여야 한다(중복 결제·무료 지급 없음).
     * 꺼져 있으면(직접 Vault 결제) 모든 봇이 0건이어야 하며, 잔액 대조가 같은 역할을 한다.
     */
    private static Map.Entry<Boolean, String> receipts(Map<UUID, Long> before, Map<UUID, Integer> got, Ctx c, List<Bot> bots) {
        long rows = 0;
        int items = 0;
        var mismatches = new ArrayList<String>();
        for (var bot : bots) {
            long delta = confirmed(c, bot) - before.get(bot.id);
            rows += delta;
            items += got.get(bot.id);
            if (delta != 0 && delta != got.get(bot.id)) {
                mismatches.add(bot.name + " 거래 " + delta + " 아이템 " + got.get(bot.id));
            }
        }
        boolean direct = rows == 0;
        boolean ok = mismatches.isEmpty() && (direct || rows == items);
        return Map.entry(ok, "ledgerRows=" + rows + ", items=" + items + (direct ? " (직접 결제 경로)" : " (영수증 경로)")
                + (mismatches.isEmpty() ? "" : " 불일치 " + mismatches));
    }

    /** 작업대 이용료: 주기마다 메인 스레드에서 Vault 출금, 국고 기록은 비동기. 실행기가 E급 목재 이용료를 100원으로 둔다. */
    private static void workbenchFee(Ctx c, int n, int rounds) {
        String id = "L-1-workbench-fee-" + n;
        long fee = 100;
        var bots = new ArrayList<Bot>();
        for (int i = 0; i < n; i++) {
            var bot = c.join("lw" + n + "_" + i);
            c.clearInventory(bot);
            c.console("shkpro grant " + bot.name + " woodworking " + Ctx.ADMIN_REASON);
            bots.add(bot);
        }
        boolean licensed = true;
        for (var bot : bots) {
            licensed &= c.await(() -> WorkbenchPhases.owned(c, bot, "woodworking") == 1, T);
            c.console("shkpro equip " + bot.name + " woodworking " + Ctx.ADMIN_REASON);
        }
        for (var bot : bots) {
            licensed &= c.await(() -> WorkbenchPhases.active(c, bot, "woodworking") == 1, T);
        }
        boolean ready = licensed;
        c.scenario(id, REFS, () -> {
            var ledger = new Ledger();
            for (var bot : bots) {
                c.clearInventory(bot);
                // rounds 주기 이상 분량. 실패 주기는 재료 일부만 잃어 주기 수가 rounds보다 많을 수 있다. 다 쓰면 재료 부족으로 멈춘다.
                c.give(bot, LOG_E, 8 * rounds);
                c.setBalance(bot, 100_000);
                WorkbenchPhases.openHeadless(c, bot, "woodworking_basic");
                c.command(bot, "작업대 레시피 lumber_e", null, 300);
            }
            String feeRows = "SELECT COUNT(*) FROM treasury_entries WHERE ref_key LIKE 'workbench:%'";
            long rowsBefore = c.coreScalar(feeRows);
            ledger.begin(c, bots);
            var meter = TickMeter.start(c);
            long started = System.nanoTime();
            sameTick(c, bots, "작업대 시작");
            c.await(() -> bots.stream().allMatch(bot -> !WorkbenchPhases.wb(c, bot, "state").equals("running")),
                    rounds * 2_000L + T);
            long millis = (System.nanoTime() - started) / 1_000_000;
            String ticks = meter.stop(c);
            int cycles = 0;
            int failures = 0;
            var stops = new ArrayList<String>();
            for (var bot : bots) {
                int done = WorkbenchPhases.wbInt(c, bot, "produced") + WorkbenchPhases.wbInt(c, bot, "failed");
                cycles += done;
                // 실패 = 재료 소진 말고 다른 이유로 멈췄거나(이용료 출금 실패면 no_money) 한 주기도 돌지 못한 봇
                var reason = WorkbenchPhases.wb(c, bot, "reason");
                if (done < rounds || !reason.equals("no_materials")) {
                    failures++;
                    stops.add(bot.name + "=" + reason + "/" + done);
                }
                ledger.add(bot, -fee * done);
                c.command(bot, "작업대 닫기", null, 300);
            }
            int total = cycles;
            boolean recorded = c.await(() -> c.coreScalar(feeRows) - rowsBefore == total, T);
            var settled = ledger.settle(c, bots);
            c.check(id, REFS, ready && settled.getKey() && recorded && failures == 0,
                    summary(n, rounds, failures, millis, ticks, settled.getValue())
                            + ", ledgerRows=" + (c.coreScalar(feeRows) - rowsBefore) + ", cycles=" + cycles + ", 라이센스=" + ready
                            + (stops.isEmpty() ? "" : ", 이상 정지 " + stops));
        });
    }

    /** 농지 구매 서류: DB 조회 뒤 메인 스레드에서 결제(영수증 경로가 있으면 그쪽). 라운드마다 가방을 비워 다시 산다. */
    private static void farmingDeed(Ctx c, int n, int rounds) throws Exception {
        String id = "L-1-farm-deed-" + n;
        long price = 10_000;
        var bots = new ArrayList<Bot>();
        for (int i = 0; i < n; i++) {
            bots.add(FarmingPhases.farmer(c, "lf" + n + "_" + i + "_", 9, 0));
        }
        c.scenario(id, REFS + ", FARMING-DEC-004", () -> {
            var ledger = new Ledger();
            for (var bot : bots) {
                c.setBalance(bot, 1_000_000);
            }
            ledger.begin(c, bots);
            var txBefore = new LinkedHashMap<UUID, Long>();
            var got = new LinkedHashMap<UUID, Integer>();
            for (var bot : bots) {
                txBefore.put(bot.id, confirmed(c, bot));
                got.put(bot.id, 0);
            }
            int failures = 0;
            var meter = TickMeter.start(c);
            long started = System.nanoTime();
            for (int round = 0; round < rounds; round++) {
                for (var bot : bots) {
                    c.clearInventory(bot);
                }
                sameTick(c, bots, "농지 서류구매 1");
                c.await(() -> bots.stream().allMatch(bot -> c.count(bot, FarmingPhases.DEED_1) == 1), T);
                c.ticks(10);
                for (var bot : bots) {
                    int deeds = c.count(bot, FarmingPhases.DEED_1);
                    failures += deeds == 1 ? 0 : 1;
                    got.merge(bot.id, deeds, Integer::sum);
                    ledger.add(bot, -price * deeds);
                }
            }
            long millis = (System.nanoTime() - started) / 1_000_000;
            String ticks = meter.stop(c);
            var settled = ledger.settle(c, bots);
            var rows = receipts(txBefore, got, c, bots);
            c.check(id, REFS + ", FARMING-DEC-004", settled.getKey() && rows.getKey() && failures == 0,
                    summary(n, rounds, failures, millis, ticks, settled.getValue()) + ", " + rows.getValue());
        });
    }

    /** 도축 입장권 추가 구매: 구매 기록(비동기) 뒤 메인 스레드에서 Vault 출금. */
    private static void slaughterTicket(Ctx c, int n, int rounds) {
        String id = "L-1-slaughter-ticket-" + n;
        long price = 200_000;
        var bots = new ArrayList<Bot>();
        for (int i = 0; i < n; i++) {
            bots.add(SlaughterPhases.prepare(c, "ls" + n + "_" + i, false));
        }
        c.scenario(id, REFS + ", POLICIES-POL-035", () -> {
            var ledger = new Ledger();
            ledger.begin(c, bots);
            var txBefore = new LinkedHashMap<UUID, Long>();
            for (var bot : bots) {
                txBefore.put(bot.id, confirmed(c, bot));
            }
            var meter = TickMeter.start(c);
            long started = System.nanoTime();
            for (int round = 0; round < rounds; round++) {
                int expected = round + 1;
                sameTick(c, bots, "도축장 입장권구매 추가 1");
                c.await(() -> bots.stream().allMatch(bot -> c.count(bot, SlaughterPhases.TICKET) >= expected), T);
                c.ticks(10);
            }
            long millis = (System.nanoTime() - started) / 1_000_000;
            String ticks = meter.stop(c);
            int failures = 0;
            var got = new LinkedHashMap<UUID, Integer>();
            for (var bot : bots) {
                int tickets = c.count(bot, SlaughterPhases.TICKET);
                failures += Math.abs(rounds - tickets);
                got.put(bot.id, tickets);
                ledger.add(bot, -price * tickets);
            }
            var settled = ledger.settle(c, bots);
            var rows = receipts(txBefore, got, c, bots);
            c.check(id, REFS + ", POLICIES-POL-035", settled.getKey() && rows.getKey() && failures == 0,
                    summary(n, rounds, failures, millis, ticks, settled.getValue()) + ", " + rows.getValue());
            for (var bot : bots) {
                c.clearInventory(bot);
            }
        });
    }

    /** 알바 급여: 국고 출금(비동기 트랜잭션) 뒤 메인 스레드에서 Vault 입금. 모든 근무의 시작 시각을 같은 틱에 앞당겨 같은 틱에 지급되게 한다. */
    private static void partTimePay(Ctx c, int n, int rounds) throws Exception {
        String id = "L-1-parttime-pay-" + n;
        long wage = 1_500;
        String treasurySql = "SELECT balance FROM treasury_accounts WHERE account_id = 'treasury'";
        var bots = new ArrayList<Bot>();
        for (int i = 0; i < n; i++) {
            var bot = c.join("lp" + n + "_" + i);
            c.clearInventory(bot);
            c.setBalance(bot, 0);
            int x = 40 + 3 * i;
            c.run(() -> {
                var world = Bukkit.getWorlds().getFirst();
                bot.player().teleport(new Location(world, x + 0.5, world.getHighestBlockYAt(x, 40) + 1, 40.5));
            });
            bots.add(bot);
        }
        c.ticks(10);
        c.console("shktreasury deposit treasury " + (wage * n * rounds * 2) + " runtime-load");
        c.await(() -> c.coreScalar(treasurySql) >= wage * n * rounds, T);
        for (int i = 0; i < n; i++) {
            var bot = bots.get(i);
            c.run(bot::take);
            c.console("shkjob start " + bot.name + " ld" + i);
        }
        boolean started = c.await(() -> bots.stream().allMatch(bot -> bot.saw("근무 시작 ·")), T);
        var shifts = (Map<?, ?>) FacilityPhases.shifts(c);
        c.scenario(id, REFS, () -> {
            var ledger = new Ledger();
            ledger.begin(c, bots);
            long treasuryBefore = c.coreScalar(treasurySql);
            String payRows = "SELECT COUNT(*) FROM treasury_entries WHERE account_id = 'treasury' AND ref_key LIKE 'parttime:%'";
            long rowsBefore = c.coreScalar(payRows);
            var meter = TickMeter.start(c);
            long begin = System.nanoTime();
            for (int round = 0; round < rounds; round++) {
                long due = wage * (round + 1);
                c.run(() -> {
                    for (var bot : bots) {
                        var shift = shifts.get(bot.id);
                        if (shift == null) {
                            continue;
                        }
                        try {
                            var startedAt = shift.getClass().getDeclaredField("startedAt");
                            startedAt.setAccessible(true);
                            startedAt.setLong(shift, startedAt.getLong(shift) - 601_000);
                        } catch (ReflectiveOperationException e) {
                            throw new IllegalStateException(e);
                        }
                    }
                });
                c.await(() -> bots.stream().allMatch(bot -> c.balance(bot) >= due), T);
            }
            long millis = (System.nanoTime() - begin) / 1_000_000;
            String ticks = meter.stop(c);
            c.sleep(2_000);
            int failures = 0;
            for (var bot : bots) {
                failures += (int) Math.abs(rounds - (long) c.balance(bot) / wage);
                ledger.add(bot, wage * rounds);
            }
            // 근무를 끝내기 전에 대조한다 (퇴근 처리와 섞이지 않게).
            var settled = ledger.settle(c, bots);
            double paidSum = bots.stream().mapToDouble(c::balance).sum();
            long treasuryDelta = treasuryBefore - c.coreScalar(treasurySql);
            long rows = c.coreScalar(payRows) - rowsBefore;
            for (var bot : bots) {
                c.console("shkjob stop " + bot.name);
            }
            c.check(id, REFS, started && settled.getKey() && failures == 0 && rows == (long) n * rounds
                            && Math.abs(treasuryDelta - paidSum) < 0.001,
                    summary(n, rounds, failures, millis, ticks, settled.getValue())
                            + ", ledgerRows=" + rows + "/" + ((long) n * rounds) + ", 국고 감소 " + treasuryDelta + " = 지급 합계 "
                            + (long) paidSum + ", 근무 시작=" + started);
        });
    }
}
