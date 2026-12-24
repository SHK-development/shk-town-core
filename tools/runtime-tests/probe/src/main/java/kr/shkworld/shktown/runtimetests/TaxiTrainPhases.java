package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.TransitProbe.detail;
import static kr.shkworld.shktown.runtimetests.TransitProbe.edit;
import static kr.shkworld.shktown.runtimetests.TransitProbe.ended;
import static kr.shkworld.shktown.runtimetests.TransitProbe.fill;
import static kr.shkworld.shktown.runtimetests.TransitProbe.ground;
import static kr.shkworld.shktown.runtimetests.TransitProbe.near;
import static kr.shkworld.shktown.runtimetests.TransitProbe.register;
import static kr.shkworld.shktown.runtimetests.TransitProbe.registerBlock;
import static kr.shkworld.shktown.runtimetests.TransitProbe.sneak;
import static kr.shkworld.shktown.runtimetests.TransitProbe.stand;
import static kr.shkworld.shktown.runtimetests.TransitProbe.trips;
import static kr.shkworld.shktown.runtimetests.TransitProbe.useBlock;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import net.momirealms.craftengine.bukkit.api.CraftEngineBlocks;
import net.momirealms.craftengine.core.util.Key;
import org.bukkit.Bukkit;
import org.bukkit.Difficulty;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Interaction;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/**
 * 택시와 기차 (transit.md 10장, 교통 기획서 3장·6장 가항). {@code taxi-train}은 마지막에 네 가지 이용을 도중에 둔 채 강제 종료하고,
 * {@code after-taxi-train}이 재시작 복구를 본다. 칸 수와 기차 간격은 배포 기본값 그대로다.
 *
 * <ul>
 *   <li>TAXI-sign: 승차장 표지판을 우클릭하면 휴대폰을 열라고 안내한다. 휴대폰을 들고 있으면 안내하지 않는다.</li>
 *   <li>TAXI-call: 승차장 밖에서는 부를 수 없다. 부르면 3초 뒤 칸에 타고 거리만큼 지나 도착하며, 같은 종류만 재사용 대기가 걸린다.</li>
 *   <li>TAXI-full: 21명이 같은 틱에 부르면 20명만 타고, 일반 칸이 다 차면 일반만 거절하고 VIP는 부를 수 있다.</li>
 *   <li>TAXI-vip: 프리미엄과 도로가 있어야 부른다. 2초에 움직이면 모두 돌려받고 재사용 대기가 없다.</li>
 *   <li>TAXI-moved: 탄 동안 운영자나 다른 기능이 멀리 옮기면 돌려주고 재사용 대기가 없다.</li>
 *   <li>TAXI-quit: 탄 뒤 접속을 끊으면 출발지로 돌아오고 요금은 그대로이며 재사용 대기가 걸린다.</li>
 *   <li>TAXI-fail: 내릴 자리가 없으면 부른 곳으로 돌아와 돌려받고 재사용 대기가 없다.</li>
 *   <li>TRAIN-ticket: 판매원 가까이에서만 사고, 산 만큼만 낸다.</li>
 *   <li>TRAIN-ride: 개찰구에서 표 1장을 쓰고 대기 구역에 있다가 다음 출발 때 상대 역으로 간다.</li>
 *   <li>TRAIN-ready: 재사용 대기가 끝나면 다시 탈 수 있다고 알린다.</li>
 *   <li>TRAIN-cancel: 웅크려 취소 화면을 불러도 기다림은 유지되고, 취소하면 승강장으로 가며 표는 돌려받지 않는다.</li>
 *   <li>TRAIN-quit, TRAIN-fail: 접속 종료는 표를 돌려받지 않고, 이동 실패는 돌려받으며 재사용 대기가 없다.</li>
 *   <li>TRANSIT-recover: 강제 종료 뒤 대기·탑승 중 택시와 기차표는 돌려받고 버스는 정산한다. 두 번 처리하지 않는다.</li>
 * </ul>
 * 한계: 화면, 홀로그램, 표지판 모양은 실제 클라이언트에서 본다.
 */
final class TaxiTrainPhases {
    private static final String REFS = "transit.md 10장 (TRANSIT-REQ-080~097)";
    private static final String TICKET = "shktown:transit_train_ticket";
    /** 기본 transit.yml의 taxi.vip.roads에 있는 도로 블록. */
    private static final Key ROAD = Key.of("customblock:road_7");
    /** transit.yml 기본 파일의 기차 재사용 대기 줄. 빈칸 수가 달라 택시 줄과 구분된다. */
    private static final String TRAIN_COOLDOWN = "cooldown-seconds: 300         #";
    private static final long T = 65_000;
    /** 출발 (400.5, 800.5) → 건물 (430.5, 840.5): 맨해튼 거리 70. */
    private static final long FARE = 4_500 + 10 * 70;
    private static final long VIP_FARE = 6_500 + 10 * 70;

    private TaxiTrainPhases() {
    }

    static String run(Ctx c) throws IOException {
        if (c.phase.startsWith("after-")) {
            recovered(c);
            Files.delete(TransitProbe.data().resolve("transit.yml")); // 다음 기동이 기본 파일을 다시 만든다
            Files.delete(TransitProbe.data().resolve("locations.yml"));
            return "stop";
        }
        var world = c.main(() -> Bukkit.getWorlds().getFirst());
        c.run(() -> world.setDifficulty(Difficulty.PEACEFUL)); // 기다리는 봇이 몬스터에게 기절하지 않게
        var admin = c.join("tt_admin", "shktown.mapsetup", "shktown.admin", "shktown.transit.admin");
        var stand = ground(c, world, 400.5, 800.5);
        var building = ground(c, world, 430.5, 840.5);
        var walled = ground(c, world, 420.5, 860.5);
        var cell = ground(c, world, 400.5, 900.5);
        var vipCell = ground(c, world, 400.5, 940.5);
        register(c, admin, "taxi_01", stand);
        register(c, admin, "building_01", building);
        register(c, admin, "building_03", walled);
        fill(c, walled, Material.STONE);
        register(c, admin, "taxi_cabin_1", cell);
        register(c, admin, "taxi_cabin_2", ground(c, world, 408.5, 900.5));
        register(c, admin, "taxi_cabin_row2", ground(c, world, 400.5, 908.5));
        register(c, admin, "taxi_vip_cabin_1", vipCell);
        register(c, admin, "taxi_vip_cabin_2", ground(c, world, 408.5, 940.5));
        register(c, admin, "taxi_vip_cabin_row2", ground(c, world, 400.5, 948.5));
        taxi(c, admin, stand, building, cell, vipCell);
        TaxiScenePhases.run(c, admin, stand, building, FARE);

        var gate = ground(c, world, 600.5, 600.5);
        var hall = ground(c, world, 620.5, 600.5);
        var platform = ground(c, world, 640.5, 600.5);
        var platform2 = ground(c, world, 640.5, 700.5);
        registerBlock(c, admin, "train_gate_1", gate);
        register(c, admin, "train_hall_1", hall);
        register(c, admin, "train_platform_1", platform);
        register(c, admin, "train_seller_1", gate.clone().add(3, 0, 0));
        registerBlock(c, admin, "train_gate_2", ground(c, world, 600.5, 700.5));
        register(c, admin, "train_hall_2", ground(c, world, 620.5, 700.5));
        register(c, admin, "train_platform_2", platform2);
        train(c, gate, hall, platform, platform2);
        return crash(c, admin, stand, cell, gate, hall);
    }

    // --- 택시 ---

    /** 승차장 표지판을 우클릭하고 받은 말. 표지판이 없으면 null. itemToo면 클라이언트가 물건을 쓴 신호까지 보낸 것으로 한다. */
    private static List<String> clickSign(Ctx c, Bot bot, ItemStack hand, boolean itemToo) {
        boolean clicked = c.await(() -> bot.player().getNearbyEntities(8, 6, 8).stream().filter(Interaction.class::isInstance)
                .findFirst().map(sign -> {
                    bot.take();
                    bot.player().getInventory().setItemInMainHand(hand);
                    Bukkit.getPluginManager().callEvent(new PlayerInteractEntityEvent(bot.player(), sign, EquipmentSlot.HAND));
                    if (itemToo) {
                        Bukkit.getPluginManager().callEvent(new PlayerInteractEvent(bot.player(), Action.RIGHT_CLICK_AIR, hand, null,
                                BlockFace.SELF, EquipmentSlot.HAND));
                    }
                    return true;
                }).orElse(false), 5_000);
        c.ticks(10);
        return clicked ? c.main(bot::take) : null;
    }

    private static long phonesOpened(List<String> told) {
        return told == null ? -1 : told.stream().filter(line -> line.contains("스마트폰 화면이 아직 준비되지")).count();
    }

    private static void taxi(Ctx c, Bot admin, Location stand, Location building, Location cell, Location vipCell) {
        c.scenario("TAXI-sign", REFS, () -> {
            var bot = c.join("tt_sign");
            stand(c, bot, stand.clone().add(2, 0, 0));
            c.ticks(30); // 접속하고 받는 휴대폰
            var bare = clickSign(c, bot, null, false);
            // 이 단계의 설정에는 폰 메뉴가 없어, 휴대폰이 열릴 때마다 준비되지 않았다는 안내가 한 번 온다
            var phone = clickSign(c, bot, Ctx.item("shktown:service_smartphone", 1), false);
            var both = clickSign(c, bot, Ctx.item("shktown:service_smartphone", 1), true);
            c.check("TAXI-sign", REFS + " 표지판을 우클릭하면 휴대폰을 열라고 안내하고, 휴대폰을 들고 있으면 휴대폰이 한 번 열린다",
                    Ctx.has(bare, "택시 앱을 열어") && phonesOpened(bare) == 0 && !Ctx.has(phone, "택시 앱을 열어") && phonesOpened(phone) == 1
                            && !Ctx.has(both, "택시 앱을 열어") && phonesOpened(both) == 1,
                    "맨손=" + bare + ", 휴대폰=" + phone + ", 물건 신호까지=" + both);
            c.run(bot::quit);
        });

        c.scenario("TAXI-call", REFS, () -> {
            var bot = c.join("tt_call");
            c.setBalance(bot, 100_000);
            stand(c, bot, stand.clone().add(12, 0, 0));
            var away = choose(c, bot, "일반");
            stand(c, bot, stand.clone().add(2, 0, 0));
            var offers = choose(c, bot, "일반");
            // 같은 틱에 두 번 골라도 한 번만 부른다
            c.run(() -> {
                bot.take();
                bot.player().performCommand("교통 이용 building_01");
                bot.player().performCommand("교통 이용 building_01");
            });
            boolean called = c.await(() -> bot.saw("택시가 예약되었습니다. 3초 후 탑승합니다"), 5_000);
            long began = System.currentTimeMillis();
            boolean inside = c.await(() -> near(bot, cell), 6_000);
            long waited = System.currentTimeMillis() - began;
            boolean bar = c.await(() -> bot.saw("[택시]"), 2_000);
            boolean there = c.await(() -> bot.saw("에 도착했습니다") && near(bot, building), 10_000);
            long rode = System.currentTimeMillis() - began - waited;
            boolean paid = ended(c, bot, "TAXI COMPLETED " + FARE + " 0 " + FARE / 2, 100_000, FARE) && trips(c, bot) == 1;
            long treasury = TransitProbe.treasury(c, bot);
            stand(c, bot, stand);
            var again = choose(c, bot, "일반");
            c.check("TAXI-call", REFS, Ctx.has(away, "표지판 가까이에서") && Ctx.has(offers, "building_01") && called && inside && bar && there && paid
                    && treasury == FARE / 2 && waited >= 2_500 && waited <= 4_500 && rode >= 3_300 && rode <= 5_500
                    && Ctx.has(again, "뒤에 다시 부를 수"), "승차장 밖=" + away + ", 목록=" + offers + ", 호출 " + called + ", 탑승 " + inside + " " + waited
                            + "ms, 도착 " + there + " " + rode + "ms(4초), " + detail(c, bot, 100_000) + ", 국고 원장 " + treasury + ", 다시=" + again);
            c.run(bot::quit);
        });

        c.scenario("TAXI-vip", REFS, () -> {
            var bot = c.join("tt_vip");
            c.setBalance(bot, 100_000);
            var road = stand.clone().add(0, 0, -12);
            stand(c, bot, road);
            edit(c, "    roads:", "    roads: []\n    old-roads:");
            var closed = choose(c, bot, "VIP");
            edit(c, "    roads: []\n    old-roads:", "    roads:");
            var normal = choose(c, bot, "VIP");
            c.console("shkpremium give tt_vip 1 " + Ctx.ADMIN_REASON);
            c.ticks(40);
            var noRoad = choose(c, bot, "VIP");
            c.run(() -> CraftEngineBlocks.place(road.clone().add(5, -1, 0), ROAD, false));
            var far = choose(c, bot, "VIP");
            c.run(() -> CraftEngineBlocks.place(road.clone().add(2, -1, 0), ROAD, false));
            boolean called = callVip(c, bot);
            c.ticks(40);
            boolean held = 100_000 - c.balance(bot) > VIP_FARE - 1;
            c.run(() -> bot.player().teleport(road.clone().add(1, 0, 0)));
            boolean told = c.await(() -> bot.saw("이용료를 전액 반환했습니다"), 5_000);
            boolean refunded = 100_000 == settledBalance(c, bot, 100_000);
            boolean noCooldown = callVip(c, bot);
            boolean inside = c.await(() -> near(bot, vipCell), 6_000);
            boolean there = c.await(() -> bot.saw("에 도착했습니다"), 10_000);
            var record = detail(c, bot, 100_000);
            c.check("TAXI-vip", REFS, Ctx.has(closed, "지금은 부를 수 없는 택시") && Ctx.has(normal, "프리미엄 이용자만") && Ctx.has(noRoad, "도로 가까이에서") && Ctx.has(far, "도로 가까이에서") && called && held && told && refunded
                    && noCooldown && inside && there, "도로 목록이 비면=" + closed + ", 일반 이용자=" + normal + ", 도로 없음=" + noRoad + ", 도로가 5블록 밖=" + far + ", 호출 " + called + ", 2초에 이동 환불 " + told + "/"
                            + refunded + ", 바로 다시 부름 " + noCooldown + ", 탑승 " + inside + ", 도착 " + there + ", " + record);
            c.run(bot::quit);
        });

        c.scenario("TAXI-full", REFS, () -> {
            var bots = new java.util.ArrayList<Bot>();
            for (int i = 0; i < 21; i++) {
                var bot = c.join("tt_full_" + i);
                c.setBalance(bot, 100_000);
                bots.add(bot);
                stand(c, bot, stand);
            }
            var last = bots.getLast();
            c.console("shkpremium give " + last.player().getName() + " 1 " + Ctx.ADMIN_REASON);
            c.ticks(40);
            // 21명이 같은 틱에 부른다
            c.run(() -> bots.forEach(bot -> {
                bot.take();
                bot.player().performCommand("교통 택시 일반");
            }));
            c.run(() -> bots.forEach(bot -> bot.player().performCommand("교통 이용 building_01")));
            boolean twenty = c.await(() -> bots.stream().filter(bot -> bot.saw("택시가 예약되었습니다")).count() == 20, 10_000);
            boolean full = c.main(() -> last.saw("이용 가능한 택시가 없습니다"));
            boolean unpaid = c.balance(last) == 100_000;
            var cells = c.commandAny(admin, "shktransit cells", 5_000, "일반 택시 칸");
            stand(c, last, stand.clone().add(0, 0, -12));
            boolean vip = callVip(c, last);
            c.await(() -> bots.subList(0, 20).stream().allMatch(bot -> bot.saw("[택시]")), 8_000);
            long apart = c.main(() -> bots.subList(0, 20).stream().map(bot -> bot.player().getLocation().toBlockLocation().toVector()).distinct().count());
            boolean done = c.await(() -> bots.stream().allMatch(bot -> bot.saw("에 도착했습니다")), 20_000);
            c.ticks(20);
            var after = c.commandAny(admin, "shktransit cells", 5_000, "VIP 택시");
            c.check("TAXI-full", REFS, twenty && full && unpaid && Ctx.has(cells, "일반 택시 칸 20개 중 0개") && vip && apart == 20 && done
                    && Ctx.has(after, "일반 택시 칸 20개 중 20개"), "20명 예약 " + twenty + ", 21번째 거절 " + full + "/결제 없음 " + unpaid + ", 운영자 현황="
                            + cells.getFirst() + ", VIP " + vip + ", 서로 다른 칸 " + apart + ", 모두 도착 " + done + ", 끝난 뒤=" + after);
            bots.forEach(bot -> c.run(bot::quit));
        });

        c.scenario("TAXI-moved", REFS, () -> {
            var bot = c.join("tt_moved");
            c.setBalance(bot, 100_000);
            stand(c, bot, stand);
            boolean inside = call(c, bot, "building_01") && c.await(() -> bot.saw("[택시]"), 6_000);
            var away = cell.clone().add(0, 0, -300);
            stand(c, bot, away);
            boolean refunded = ended(c, bot, "TAXI FAILED " + FARE + " " + FARE + " 0", 100_000, 0) && c.main(() -> near(bot, away));
            stand(c, bot, stand);
            var again = choose(c, bot, "일반");
            c.check("TAXI-moved", REFS, inside && refunded && Ctx.has(again, "갈 수 있는 곳"), "탑승 " + inside + ", 옮겨지면 환불하고 그 자리 " + refunded
                    + ", " + detail(c, bot, 100_000) + ", 다시=" + again);
            c.run(bot::quit);
        });

        c.scenario("TAXI-quit", REFS, () -> {
            var bot = c.join("tt_quit");
            c.setBalance(bot, 100_000);
            stand(c, bot, stand);
            boolean inside = call(c, bot, "building_01") && c.await(() -> bot.saw("[택시]"), 6_000);
            c.run(bot::quit);
            c.ticks(40);
            var back = c.join("tt_quit");
            boolean origin = c.await(() -> near(back, stand) && back.saw("접속이 끊겨 밖으로"), 10_000);
            boolean paid = ended(c, back, "TAXI COMPLETED " + FARE + " 0 " + FARE / 2, 100_000, FARE);
            var again = choose(c, back, "일반");
            c.check("TAXI-quit", REFS, inside && origin && paid && Ctx.has(again, "뒤에 다시 부를 수"), "탑승 " + inside + ", 출발지 " + origin + ", "
                    + detail(c, back, 100_000) + ", 다시=" + again);
            c.run(back::quit);
        });

        c.scenario("TAXI-fail", REFS, () -> {
            var bot = c.join("tt_fail");
            c.setBalance(bot, 100_000);
            stand(c, bot, stand);
            long fare = 4_500 + 10 * 80;
            boolean called = call(c, bot, "building_03");
            boolean told = c.await(() -> bot.saw("모두 돌려드렸습니다"), 15_000);
            boolean back = c.await(() -> near(bot, stand), 5_000);
            boolean refunded = ended(c, bot, "TAXI FAILED " + fare + " " + fare + " 0", 100_000, 0);
            var again = choose(c, bot, "일반");
            c.check("TAXI-fail", REFS, called && told && back && refunded && Ctx.has(again, "갈 수 있는 곳"), "호출 " + called + ", 환불 안내 " + told
                    + ", 부른 곳 " + back + ", " + detail(c, bot, 100_000) + ", 다시=" + again);
            c.run(bot::quit);
        });
    }

    /** 휴대폰에서 종류를 고른 결과. 화면이 열리면 글이 없으므로 같은 틱에 목록도 부른다. */
    private static java.util.List<String> choose(Ctx c, Bot bot, String kind) {
        c.run(() -> {
            bot.take();
            bot.player().performCommand("교통 택시 " + kind);
            bot.player().performCommand("교통 목록");
        });
        c.ticks(5);
        return c.main(bot::take);
    }

    static boolean call(Ctx c, Bot bot, String to) {
        choose(c, bot, "일반");
        return Ctx.has(c.commandAny(bot, "교통 이용 " + to, 5_000, "택시가 예약되었습니다"), "택시가 예약되었습니다");
    }

    private static boolean callVip(Ctx c, Bot bot) {
        choose(c, bot, "VIP");
        return Ctx.has(c.commandAny(bot, "교통 이용 building_01", 5_000, "택시가 예약되었습니다"), "택시가 예약되었습니다");
    }

    private static double settledBalance(Ctx c, Bot bot, double expected) {
        for (int i = 0; i < 20 && c.balance(bot) != expected; i++) {
            c.ticks(5);
        }
        return c.balance(bot);
    }

    // --- 기차 ---

    private static void train(Ctx c, Location gate, Location hall, Location platform, Location platform2) {
        c.scenario("TRAIN-ticket", REFS, () -> {
            var bot = c.join("tt_ticket");
            c.setBalance(bot, 10_000);
            stand(c, bot, gate.clone().add(40, 0, 0));
            var away = c.commandAny(bot, "교통 기차표 2", 5_000, "판매원 가까이에서", "샀습니다");
            stand(c, bot, gate);
            var bought = c.commandAny(bot, "교통 기차표 2", 5_000, "샀습니다");
            boolean two = ended(c, bot, "TICKET COMPLETED 2000 0 1000", 10_000, 2_000) && c.count(bot, TICKET) == 2;
            var poor = c.commandAny(bot, "교통 기차표 9", 5_000, "잔액이 부족합니다", "샀습니다");
            c.check("TRAIN-ticket", REFS, Ctx.has(away, "판매원 가까이에서") && Ctx.has(bought, "샀습니다") && two && Ctx.has(poor, "잔액이 부족합니다")
                    && c.count(bot, TICKET) == 2, "멀리서=" + away + ", 구매=" + bought + ", 부족=" + poor + ", 표 " + c.count(bot, TICKET) + "장, "
                            + detail(c, bot, 10_000));
            c.run(bot::quit);
        });

        c.scenario("TRAIN-ride", REFS, () -> {
            var bot = c.join("tt_train");
            stand(c, bot, gate);
            c.run(bot::take);
            useBlock(c, bot, gate);
            boolean none = c.await(() -> bot.saw("기차표가 없습니다"), 5_000);
            c.give(bot, TICKET, 2);
            boolean waits = enter(c, bot, gate, hall) && c.count(bot, TICKET) == 1;
            stand(c, bot, hall.clone().add(40, 0, 0)); // 대기 구역을 벗어나면 되돌린다
            boolean kept = c.await(() -> near(bot, hall), 5_000);
            boolean there = c.await(() -> bot.saw("에 도착했습니다") && near(bot, platform2), T);
            long second = System.currentTimeMillis() / 1000 % 60;
            boolean closed = ended(c, bot, "TRAIN COMPLETED 0 0 0", c.balance(bot), 0);
            c.run(bot::take);
            stand(c, bot, gate);
            useBlock(c, bot, gate);
            boolean cooldown = c.await(() -> bot.saw("뒤에 다시 탈 수 있습니다"), 5_000);
            boolean early = bot.saw("이제 기차를 다시 탈 수 있습니다");
            TransitProbe.edit(c, TRAIN_COOLDOWN, "cooldown-seconds: 5 #");
            boolean ready = c.await(() -> bot.saw("이제 기차를 다시 탈 수 있습니다"), 10_000);
            TransitProbe.edit(c, "cooldown-seconds: 5 #", TRAIN_COOLDOWN);
            c.check("TRAIN-ready", REFS, !early && ready, "대기 중 알림 " + early + ", 끝난 뒤 알림 " + ready);
            c.check("TRAIN-ride", REFS, none && waits && kept && there && second <= 1 && closed && cooldown && c.count(bot, TICKET) == 1, "표 없음 " + none + ", 대기 "
                    + waits + ", 벗어나면 되돌림 " + kept + ", 도착 " + there + " (매분 " + second + "초), 기록 [" + TransitProbe.trip(c, bot) + "], 재사용 대기 " + cooldown + ", 표 "
                    + c.count(bot, TICKET) + "장");
            c.run(bot::quit);
        });

        c.scenario("TRAIN-cancel", REFS, () -> {
            var bot = c.join("tt_cancel");
            c.give(bot, TICKET, 1);
            boolean waits = enter(c, bot, gate, hall);
            sneak(c, bot);
            c.ticks(20);
            boolean kept = c.main(() -> near(bot, hall));
            var told = c.commandAny(bot, "교통 기차취소", 5_000, "기차 탑승을 취소했습니다");
            boolean back = c.await(() -> near(bot, platform), 5_000);
            boolean closed = ended(c, bot, "TRAIN CANCELLED 0 0 0", c.balance(bot), 0);
            c.check("TRAIN-cancel", REFS, waits && kept && Ctx.has(told, "취소했습니다") && back && closed && c.count(bot, TICKET) == 0,
                    "대기 " + waits + ", 웅크려도 유지 " + kept + ", 취소=" + told + ", 승강장 " + back + ", 표 "
                            + c.count(bot, TICKET) + "장, 기록 [" + TransitProbe.trip(c, bot) + "]");
            c.run(bot::quit);
        });

        c.scenario("TRAIN-quit", REFS, () -> {
            var bot = c.join("tt_trainquit");
            c.give(bot, TICKET, 1);
            boolean waits = enter(c, bot, gate, hall);
            c.run(bot::quit);
            c.ticks(40);
            var back = c.join("tt_trainquit");
            boolean told = c.await(() -> back.saw("승강장으로 돌아왔습니다") && near(back, platform), 10_000);
            c.check("TRAIN-quit", REFS, waits && told && c.count(back, TICKET) == 0 && TransitProbe.trip(c, back).startsWith("TRAIN CANCELLED"),
                    "대기 " + waits + ", 승강장 " + told + ", 표 " + c.count(back, TICKET) + "장, 기록 [" + TransitProbe.trip(c, back) + "]");
            c.run(back::quit);
        });

        c.scenario("TRAIN-fail", REFS, () -> {
            var bot = c.join("tt_trainfail");
            c.give(bot, TICKET, 1);
            boolean waits = enter(c, bot, gate, hall);
            fill(c, platform2, Material.STONE);
            boolean told = c.await(() -> bot.saw("기차표 1장을 돌려드렸습니다") && near(bot, platform), T);
            fill(c, platform2, Material.AIR);
            boolean returned = c.count(bot, TICKET) == 1 && ended(c, bot, "TRAIN FAILED 0 0 0", c.balance(bot), 0);
            boolean again = enter(c, bot, gate, hall);
            c.check("TRAIN-fail", REFS, waits && told && returned && again, "대기 " + waits + ", 반환·승강장 " + told + ", 표·기록 " + returned
                    + ", 바로 다시 탐 " + again);
            c.commandAny(bot, "교통 기차취소", 5_000, "취소했습니다");
            c.run(bot::quit);
        });
    }

    private static boolean enter(Ctx c, Bot bot, Location gate, Location hall) {
        stand(c, bot, gate);
        c.run(bot::take);
        useBlock(c, bot, gate);
        return c.await(() -> bot.saw("기차표 1장을 사용했습니다") && near(bot, hall), 10_000);
    }

    // --- 강제 종료와 복구 ---

    private static String crash(Ctx c, Bot admin, Location stand, Location cell, Location gate, Location hall) throws IOException {
        var world = stand.getWorld();
        var stop = ground(c, world, 400.5, 400.5);
        var cabin = ground(c, world, 400.5, 600.5);
        register(c, admin, "bus_cityhall_east", stop);
        register(c, admin, "bus_workshop", ground(c, world, 440.5, 400.5));
        register(c, admin, "bus_interior_south", cabin);
        edit(c, "interval-seconds: 60", "interval-seconds: 3500"); // 종료할 때까지 출발하지 않게 한다
        edit(c, "ride: {base-seconds: 3", "ride: {base-seconds: 60");
        c.scenario("TRANSIT-crash", REFS, () -> {
            var train = c.join("tt_crash_train");
            var bus = c.join("tt_crash_bus");
            var riding = c.join("tt_crash_ride");
            var waiting = c.join("tt_crash_wait");
            for (var bot : java.util.List.of(train, bus, riding, waiting)) {
                c.setBalance(bot, 50_000);
            }
            c.give(train, TICKET, 1);
            boolean hallIn = enter(c, train, gate, hall);
            stand(c, bus, stop);
            boolean busIn = BusPhases.board(c, bus, cabin);
            stand(c, riding, stand);
            boolean taxiIn = call(c, riding, "building_01") && c.await(() -> riding.saw("[택시]"), 6_000);
            stand(c, waiting, stand);
            c.ticks(10);
            boolean reserved = call(c, waiting, "building_01");
            c.check("TRANSIT-crash", REFS, hallIn && busIn && taxiIn && reserved && c.balance(riding) == 50_000 - FARE
                    && c.balance(waiting) == 50_000 - FARE, "기차 대기 " + hallIn + ", 버스 탑승 " + busIn + ", 택시 탑승 " + taxiIn + ", 택시 대기 " + reserved);
        });
        return "halt";
    }

    private static void recovered(Ctx c) {
        c.scenario("TRANSIT-recover", REFS, () -> {
            var train = c.join("tt_crash_train");
            var bus = c.join("tt_crash_bus");
            var riding = c.join("tt_crash_ride");
            var waiting = c.join("tt_crash_wait");
            boolean ticket = c.await(() -> train.saw("기차표 1장을 돌려드렸습니다"), 10_000) && c.count(train, TICKET) == 1;
            boolean settled = ended(c, bus, "BUS COMPLETED 500 0 250", 50_000, 500);
            var refund = " " + FARE + " " + FARE + " 0";
            boolean first = ended(c, riding, "TAXI FAILED" + refund, 50_000, 0);
            boolean second = ended(c, waiting, "TAXI CANCELLED" + refund, 50_000, 0);
            c.run(train::quit);
            c.ticks(20);
            var again = c.join("tt_crash_train");
            c.ticks(60);
            boolean once = c.count(again, TICKET) == 1;
            c.check("TRANSIT-recover", REFS, ticket && settled && first && second && once, "기차표 " + ticket + "/다시 접속해도 1장 " + once + ", 버스 "
                    + detail(c, bus, 50_000) + ", 탑승 중 택시 " + detail(c, riding, 50_000) + ", 대기 중 택시 " + detail(c, waiting, 50_000));
        });
    }
}
