package kr.shkworld.shktown.runtimetests;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Interaction;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;

/**
 * 버스와 택시 (transit.md 9장, TRANSIT-REQ-050~070). 배포 기본 transit.yml을 고치지 않고, 개발자가 하는 대로 {@code /shkmap}으로
 * 지점만 등록해 운행시킨다. 남부 순환 가운데 세 곳(시청앞 → 제작소앞 → 가구점앞)만 등록한다.
 *
 * <ul>
 *   <li>BUS-map-set: 등록만으로 재시작 없이 노선이 생긴다. 정류장이 한 곳뿐이면 운행하지 않는다.</li>
 *   <li>BUS-no-cabin: 객실이 없으면 버스는 서지만 탈 수 없고 요금도 받지 않는다.</li>
 *   <li>BUS-bell: 서 있는 버스를 우클릭하면 500원을 내고 객실로 들어가며, 하차벨 블록을 우클릭하면 다음 정류장에서 내린다.</li>
 *   <li>BUS-stay: 벨을 누르지 않으면 한 바퀴를 지나도 계속 탄다. 나중에 탄 승객도 같은 객실에 있다.</li>
 *   <li>BUS-premium: 정류장 예약은 프리미엄만 된다. 예약한 정류장에서 내린다.</li>
 *   <li>BUS-quit: 객실에서 접속을 끊으면 다음 접속 때 정류장으로 돌아온다. 요금은 더 내지 않는다.</li>
 *   <li>BUS-reload: 탑승 중 노선이 바뀌면 마지막 정류장에 내린다.</li>
 *   <li>BUS-teleport: 순간이동 노선은 같은 섬의 정류장을 골라 바로 이동한다.</li>
 *   <li>TAXI-ride: 고르면 바로 건물 앞으로 이동해 요금을 한 번만 내고 재사용 대기가 걸린다. 설 자리가 없으면 환불하고 대기도 걸지 않는다.</li>
 *   <li>TAXI-wait: 설정으로 대기를 켜면 기다리는 동안 움직였을 때 요금 없이 취소된다.</li>
 * </ul>
 * 한계: 보스바·타이틀·Glyphwork 화면과 버스·택시의 모양, 웅크리기 키 입력은 실제 클라이언트에서 본다.
 */
final class BusPhases {
    private static final String REFS = "transit.md 9장 (TRANSIT-REQ-050~070)";
    private static final String TX = "TRANSIT_FARE";
    private static final long FARE = 500;
    private static final long T = 25_000;
    private static final String LINE = "남부 순환";
    private static final String CITYHALL = "bus_cityhall";
    private static final String WORKSHOP = "bus_workshop";
    private static final String FURNITURE = "bus_furniture";

    private BusPhases() {
    }

    static String run(Ctx c) throws IOException {
        Path data = Bukkit.getPluginManager().getPlugin("SHKTown").getDataFolder().toPath();
        Path locations = data.resolve("locations.yml");
        Path transit = data.resolve("transit.yml");
        byte[] locationsBefore = Files.readAllBytes(locations);
        byte[] transitBefore = Files.readAllBytes(transit);
        try {
            scenarios(c, locations, transit);
        } finally {
            Files.write(locations, locationsBefore);
            Files.write(transit, transitBefore);
            c.console("shktown reload locations " + Ctx.ADMIN_REASON);
            c.ticks(20);
        }
        return "stop";
    }

    private static String bundled(String name) throws IOException {
        try (var in = Bukkit.getPluginManager().getPlugin("SHKTown").getResource(name)) {
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private static void scenarios(Ctx c, Path locations, Path transit) {
        var world = c.main(() -> Bukkit.getWorlds().getFirst());
        var cityhall = ground(c, world, 400.5, 400.5);
        var workshop = ground(c, world, 440.5, 400.5);
        var furniture = ground(c, world, 480.5, 400.5);
        var cabin = ground(c, world, 400.5, 600.5);
        var bell = ground(c, world, 403.5, 600.5);
        var admin = c.join("bus_admin", "shktown.mapsetup", "shktown.admin", "shktown.transit.admin");
        var rider = c.join("bus_rider");
        c.setBalance(rider, 100_000);

        c.scenario("BUS-map-set", REFS, () -> {
            var first = register(c, admin, CITYHALL, cityhall);
            stand(c, rider, cityhall);
            var alone = c.commandAny(rider, "교통 목록", 5_000, "갈 수 있는 곳", "근처에서만");
            register(c, admin, WORKSHOP, workshop);
            register(c, admin, FURNITURE, furniture);
            var lines = c.commandAny(rider, "교통 목록", 5_000, "버스를 우클릭");
            boolean ok = !Ctx.has(alone, LINE) && Ctx.has(lines, LINE) && (Ctx.has(lines, "초 뒤 도착") || Ctx.has(lines, "정차 중"));
            c.check("BUS-map-set", REFS, ok, "첫 등록 응답=" + first + ", 한 곳만 등록=" + alone + ", 세 곳 등록=" + lines);
        });

        // 실행기가 옛 transit.yml을 치우고 옛 지점이 든 locations.yml을 둔 채로 켰다 (기존 설치 갱신).
        c.scenario("BUS-upgrade", REFS, () -> {
            boolean fresh = Files.readString(transit).equals(bundled("transit.yml"));
            var saved = Files.readString(locations);
            boolean kept = saved.contains("train_plaza: {world: world, x: 0.5, y: -60, z: 46.5")
                    && saved.contains("train_lumberyard: {world: world, x: 0.5, y: -60, z: 10.5");
            var errors = c.serverLog().lines()
                    .filter(line -> line.contains("ERROR]") && (line.contains("SHKTown") || line.contains("transit"))).limit(3).toList();
            c.check("BUS-upgrade", REFS, fresh && kept && errors.isEmpty(),
                    "새 transit.yml=기본 파일 " + fresh + ", 새 지점 등록 뒤에도 옛 좌표 유지 " + kept + ", 오류 줄 " + errors);
        });

        c.scenario("BUS-no-cabin", REFS, () -> {
            stand(c, rider, cityhall);
            var before = Paid.of(c, rider);
            boolean came = clickBus(c, rider);
            boolean told = c.await(() -> rider.saw("아직 준비 중이라 탈 수 없어요"), 5_000);
            c.check("BUS-no-cabin", REFS, came && told && c.main(() -> near(rider, cityhall)) && before.paid(c, rider, 0),
                    "버스 정차 " + came + ", 안내 " + told + ", " + before.detail(c, rider));
        });

        register(c, admin, "bus_interior_south", cabin);
        c.run(() -> admin.player().teleport(new Location(world, bell.getX(), bell.getY(), bell.getZ(), 0, 90)));
        c.ticks(5);
        var bellSet = c.commandAny(admin, "shkmap setblock bus_bell_south " + Ctx.ADMIN_REASON, 5_000, "bus_bell_south");
        c.ticks(20);

        c.scenario("BUS-bell", REFS, () -> {
            stand(c, rider, cityhall);
            var before = Paid.of(c, rider);
            boolean inside = board(c, rider, cabin);
            c.ticks(20); // 버스를 누른 우클릭과 이어진 것으로 걸러지지 않게 사람처럼 잠시 뒤에 누른다
            c.run(() -> rider.useOn(bell.getBlock().getRelative(0, -1, 0)));
            boolean rang = c.await(() -> rider.saw("하차벨을 눌렀어요") || rider.saw("에서 내렸어요"), 5_000);
            boolean alighted = c.await(() -> rider.saw("에서 내렸어요"), T);
            c.ticks(10);
            boolean there = c.main(() -> near(rider, workshop) || near(rider, cityhall));
            c.check("BUS-bell", REFS, inside && rang && alighted && there && before.paid(c, rider, 1),
                    "벨 등록=" + bellSet + ", 객실 " + inside + ", 벨 " + rang + ", 하차 " + alighted + "/" + there + ", "
                            + before.detail(c, rider));
        });

        c.scenario("BUS-stay", REFS, () -> {
            var other = c.join("bus_other");
            c.setBalance(other, 100_000);
            stand(c, rider, cityhall);
            stand(c, other, workshop);
            var before = Paid.of(c, rider);
            boolean inside = board(c, rider, cabin);
            boolean together = board(c, other, cabin);
            c.ticks(400); // 세 정류장 한 바퀴(15초)보다 길다
            boolean stays = c.main(() -> near(rider, cabin) && near(other, cabin));
            c.commandAny(rider, "교통 하차", T, "에서 내렸어요");
            boolean own = c.main(() -> !near(rider, cabin) && near(other, cabin)); // 벨은 누른 사람만 내린다
            c.commandAny(other, "교통 하차", T, "에서 내렸어요");
            c.check("BUS-stay", REFS, inside && together && stays && own && before.paid(c, rider, 1),
                    "객실 " + inside + "/" + together + ", 한 바퀴 뒤에도 탑승 " + stays + ", 누른 사람만 하차 " + own + ", "
                            + before.detail(c, rider));
            c.run(other::quit);
        });

        c.scenario("BUS-premium", REFS, () -> {
            stand(c, rider, cityhall);
            boolean inside = board(c, rider, cabin);
            var refused = c.commandAny(rider, "교통 하차 " + FURNITURE, 5_000, "프리미엄 이용자만");
            c.console("shkpremium give bus_rider 1 " + Ctx.ADMIN_REASON);
            c.ticks(40);
            var reserved = c.commandAny(rider, "교통 하차 " + FURNITURE, 5_000, "내려 드릴게요", "프리미엄 이용자만", "없어요");
            boolean alighted = c.await(() -> near(rider, furniture), T);
            c.check("BUS-premium", REFS, inside && Ctx.has(refused, "프리미엄 이용자만") && Ctx.has(reserved, "내려 드릴게요") && alighted,
                    "객실 " + inside + ", 일반=" + refused + ", 프리미엄=" + reserved + ", 예약한 곳 하차 " + alighted);
        });

        c.scenario("BUS-quit", REFS, () -> {
            stand(c, rider, cityhall);
            var before = Paid.of(c, rider);
            boolean inside = board(c, rider, cabin);
            c.run(rider::quit);
            c.ticks(140);
            var again = c.join("bus_rider");
            boolean back = c.await(() -> near(again, cityhall) || near(again, workshop) || near(again, furniture), 10_000);
            boolean told = c.await(() -> again.saw("마지막 정류장으로 돌아왔어요"), 5_000);
            c.run(again::quit);
            c.ticks(20);
            var third = c.join("bus_rider");
            c.ticks(40);
            boolean once = !c.main(() -> third.saw("마지막 정류장으로 돌아왔어요"));
            c.check("BUS-quit", REFS, inside && back && told && once && before.paid(c, third, 1),
                    "객실 " + inside + ", 재접속 뒤 정류장 " + back + ", 안내 " + told + ", 다시 접속하면 옮기지 않음 " + once + ", "
                            + before.detail(c, third));
            c.run(third::quit);
        });

        c.scenario("BUS-reload", REFS, () -> {
            var bot = c.join("bus_reload");
            c.setBalance(bot, 100_000);
            stand(c, bot, cityhall);
            var before = Paid.of(c, bot);
            boolean inside = board(c, bot, cabin);
            c.console("shktown reload locations " + Ctx.ADMIN_REASON);
            c.ticks(20);
            boolean keeps = c.main(() -> near(bot, cabin) && !bot.saw("노선이 바뀌어"));
            register(c, admin, "bus_police", ground(c, world, 520.5, 400.5));
            boolean told = c.await(() -> bot.saw("노선이 바뀌어"), 5_000);
            boolean stop = c.main(() -> near(bot, cityhall) || near(bot, workshop) || near(bot, furniture));
            c.check("BUS-reload", REFS, inside && keeps && told && stop && before.paid(c, bot, 1),
                    "객실 " + inside + ", 같은 설정 리로드는 계속 탐 " + keeps + ", 노선 변경 안내 " + told + ", 정류장 하차 " + stop + ", "
                            + before.detail(c, bot));
            c.run(bot::quit);
        });

        c.scenario("BUS-teleport", REFS, () -> {
            var a = ground(c, world, 400.5, 700.5);
            var b = ground(c, world, 460.5, 700.5);
            register(c, admin, "island2_a", a);
            register(c, admin, "island2_b", b);
            var shipped = Files.readString(transit);
            var opened = shipped.replaceFirst("(mode: teleport\\R\\s+enabled: )false(\\R\\s+stops: )\\[]", "$1true$2[island2_a, island2_b]");
            Files.writeString(transit, opened);
            c.console("shktown reload transit " + Ctx.ADMIN_REASON);
            c.ticks(20);
            var bot = c.join("bus_island2");
            c.setBalance(bot, 100_000);
            stand(c, bot, a);
            var before = Paid.of(c, bot);
            boolean stands = clickBus(c, bot);
            var refused = c.commandAny(bot, "교통 이용 " + CITYHALL, 5_000, "없어요", "갈 수 없어요", "도착했어요");
            var arrived = c.commandAny(bot, "교통 이용 island2_b", 5_000, "도착했어요");
            boolean there = c.main(() -> near(bot, b));
            c.check("BUS-teleport", REFS, !opened.equals(shipped) && stands && !Ctx.has(refused, "도착했어요") && there
                    && before.paid(c, bot, 1), "버스 표시 " + stands + ", 1섬 정류장=" + refused + ", 이동=" + arrived + "/" + there + ", "
                            + before.detail(c, bot));
            c.run(bot::quit);
        });

        c.scenario("TAXI-ride", REFS, () -> {
            var stand = ground(c, world, 400.5, 800.5);
            var building = ground(c, world, 430.5, 840.5);
            var walled = ground(c, world, 420.5, 860.5);
            register(c, admin, "taxi_01", stand);
            register(c, admin, "building_01", building);
            register(c, admin, "building_03", walled);
            fill(c, walled, Material.STONE);
            var bot = c.join("bus_taxi");
            c.setBalance(bot, 100_000);
            stand(c, bot, stand);
            var before = Paid.of(c, bot);
            boolean stands = clickVehicle(c, bot, 2.8F);
            var failed = c.commandAny(bot, "교통 이용 building_03", 10_000, "요금은 돌려드렸어요", "도착했어요");
            boolean refunded = Ctx.has(failed, "요금은 돌려드렸어요") && c.main(() -> near(bot, stand)) && before.paid(c, bot, 0);
            fill(c, walled, Material.AIR);
            // 같은 틱에 두 번 골라도 한 번만 받는다. 앞의 실패는 재사용 대기를 시작하지 않는다.
            c.run(() -> {
                bot.take();
                bot.player().performCommand("교통 이용 building_01");
                bot.player().performCommand("교통 이용 building_01");
            });
            boolean there = c.await(() -> bot.saw("도착했어요") && near(bot, building), 10_000);
            c.ticks(40);
            double fare = before.balance() - c.balance(bot);
            long rows = Paid.confirmed(c, bot) - before.rows();
            stand(c, bot, stand);
            var again = c.commandAny(bot, "교통 이용 building_01", 8_000, "다시 이용할 수 있어요", "도착했어요");
            boolean kept = before.balance() - c.balance(bot) == fare;
            c.check("TAXI-ride", REFS, stands && refunded && there && fare == 4_500 + 10 * (30 + 40) && rows == 1
                    && Ctx.has(again, "다시 이용할 수 있어요") && kept, "택시 표시 " + stands + ", 설 자리가 없으면 환불 " + refunded + " " + failed
                            + ", 바로 도착 " + there + ", 요금 " + fare + ", 확정 거래 " + rows + ", 다시 이용=" + again + ", 추가 요금 없음 " + kept);
            c.run(bot::quit);
        });

        c.scenario("TAXI-wait", REFS, () -> {
            var stand = ground(c, world, 400.5, 800.5);
            var building = ground(c, world, 430.5, 840.5);
            var shipped = Files.readString(transit);
            var waiting = shipped.replaceFirst("(\\R    seconds: )0 ", "$13 ");
            Files.writeString(transit, waiting);
            c.console("shktown reload transit " + Ctx.ADMIN_REASON);
            c.ticks(20);
            var bot = c.join("bus_taxi_wait");
            c.setBalance(bot, 100_000);
            stand(c, bot, stand);
            var before = Paid.of(c, bot);
            var called = c.commandAny(bot, "교통 이용 building_01", 5_000, "초 뒤", "도착했어요");
            c.run(() -> bot.player().teleport(stand.clone().add(4, 0, 0)));
            boolean told = c.await(() -> bot.saw("움직여서"), 5_000);
            c.ticks(100);
            boolean cancelled = c.main(() -> !near(bot, building)) && before.paid(c, bot, 0);
            c.check("TAXI-wait", REFS, !waiting.equals(shipped) && Ctx.has(called, "초 뒤") && told && cancelled,
                    "대기 안내=" + called + ", 취소 안내 " + told + ", 이동·요금 없음 " + cancelled + ", " + before.detail(c, bot));
            c.run(bot::quit);
        });
        c.run(admin::quit);
    }

    /** 버스가 서면 우클릭하고 객실에 들어갔는지 본다. 결제가 끝나 안내가 올 때까지 기다린다. */
    private static boolean board(Ctx c, Bot bot, Location cabin) {
        c.run(bot::take);
        return clickBus(c, bot) && c.await(() -> bot.saw("버스를 탔어요") && near(bot, cabin), 10_000);
    }

    private static boolean clickBus(Ctx c, Bot bot) {
        return clickVehicle(c, bot, 3.6F);
    }

    /** 근처의 버스·택시(우클릭 폭으로 구분)가 나타나면 우클릭한다. */
    private static boolean clickVehicle(Ctx c, Bot bot, float width) {
        return c.await(() -> bot.player().getNearbyEntities(12, 6, 12).stream()
                .filter(entity -> entity instanceof Interaction click && Math.abs(click.getInteractionWidth() - width) < 0.01)
                .findFirst().map(entity -> {
                    Bukkit.getPluginManager().callEvent(new PlayerInteractEntityEvent(bot.player(), entity, EquipmentSlot.HAND));
                    return true;
                }).orElse(false), T);
    }

    private static List<String> register(Ctx c, Bot admin, String id, Location at) {
        c.run(() -> admin.player().teleport(at));
        c.ticks(5);
        var lines = c.commandAny(admin, "shkmap set " + id + " " + Ctx.ADMIN_REASON, 5_000, id);
        c.ticks(20);
        return lines;
    }

    private static Location ground(Ctx c, World world, double x, double z) {
        return c.main(() -> new Location(world, x, world.getHighestBlockYAt((int) Math.floor(x), (int) Math.floor(z)) + 1, z));
    }

    /** 도착 지점의 기둥을 채우거나 비운다. 안전한 자리는 같은 기둥에서만 찾는다 (SafeSpots). */
    private static void fill(Ctx c, Location at, Material material) {
        c.run(() -> {
            for (int dy = 0; dy <= 4; dy++) {
                at.clone().add(0, dy, 0).getBlock().setType(material, false);
            }
        });
    }

    private static void stand(Ctx c, Bot bot, Location at) {
        c.run(() -> bot.player().teleport(at));
        c.ticks(5);
    }

    private static boolean near(Bot bot, Location at) {
        var here = bot.player().getLocation();
        return here.getWorld().equals(at.getWorld()) && here.distanceSquared(at) <= 9;
    }

    /** 이용 전 잔액과 확정된 교통 요금 거래 수. */
    private record Paid(double balance, long rows) {
        static Paid of(Ctx c, Bot bot) {
            return new Paid(c.balance(bot), confirmed(c, bot));
        }

        boolean paid(Ctx c, Bot bot, int times) {
            c.await(() -> confirmed(c, bot) == rows + times, 5_000);
            return confirmed(c, bot) == rows + times && Math.abs(balance - c.balance(bot) - FARE * times) < 0.001;
        }

        String detail(Ctx c, Bot bot) {
            return "낸 돈 " + (balance - c.balance(bot)) + ", 확정 거래 " + (confirmed(c, bot) - rows);
        }

        private static long confirmed(Ctx c, Bot bot) {
            return LoadAlphaPhases.rowsOf(c, bot, TX);
        }
    }
}
