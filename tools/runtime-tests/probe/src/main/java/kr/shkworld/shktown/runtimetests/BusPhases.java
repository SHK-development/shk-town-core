package kr.shkworld.shktown.runtimetests;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;

/**
 * 1섬 순환버스 (transit.md 9장, TRANSIT-REQ-050~056). 배포 기본 transit.yml을 고치지 않고, 개발자가 하는 대로
 * {@code /shkmap set}으로 지점만 등록해 운행시킨다. 남부 순환 가운데 세 곳(시청앞 → 제작소앞 → 가구점앞)만 등록한다.
 *
 * <ul>
 *   <li>BUS-map-set: 등록만으로 재시작 없이 노선이 생긴다. 정류장이 한 곳뿐이면 운행하지 않는다.</li>
 *   <li>BUS-no-cabin: 객실 없이 정류장마다 옮기고 목적지에서 내린다. 요금은 500원 한 번.</li>
 *   <li>BUS-cancel: 대기 취소·정류장 이탈은 요금을 받지 않는다.</li>
 *   <li>BUS-cabin: 객실로 옮기고, 하차 벨을 누르면 다음 정류장에서 내린다.</li>
 *   <li>BUS-quit: 객실에서 접속을 끊으면 다음 접속 때 정류장으로 돌아온다. 요금은 더 내지 않는다.</li>
 *   <li>BUS-reload: 탑승 중 노선이 바뀌면 마지막 정류장에 내린다.</li>
 *   <li>BUS-lap: 목적지로 되돌아가지 않고 계속 타도 한 바퀴 뒤에 내린다.</li>
 * </ul>
 * 한계: 보스바·타이틀·Glyphwork 화면의 모양과 웅크리기 키 입력은 실제 클라이언트에서 본다.
 */
final class BusPhases {
    private static final String REFS = "transit.md 9장 (TRANSIT-REQ-050~056)";
    private static final String TX = "TRANSIT_FARE";
    private static final long FARE = 500;
    private static final long T = 25_000;
    private static final String CITYHALL = "bus_cityhall";
    private static final String WORKSHOP = "bus_workshop";
    private static final String FURNITURE = "bus_furniture";
    private static final String CABIN = "bus_interior";

    private BusPhases() {
    }

    static String run(Ctx c) throws IOException {
        Path locations = Bukkit.getPluginManager().getPlugin("SHKTown").getDataFolder().toPath().resolve("locations.yml");
        byte[] original = Files.readAllBytes(locations);
        try {
            scenarios(c);
        } finally {
            Files.write(locations, original);
            c.console("shktown reload locations " + Ctx.ADMIN_REASON);
            c.ticks(20);
        }
        return "stop";
    }

    private static void scenarios(Ctx c) {
        var world = c.main(() -> Bukkit.getWorlds().getFirst());
        var cityhall = ground(c, world, 400.5, 400.5);
        var workshop = ground(c, world, 440.5, 400.5);
        var furniture = ground(c, world, 480.5, 400.5);
        var cabin = ground(c, world, 400.5, 600.5);
        var admin = c.join("bus_admin", "shktown.mapsetup", "shktown.admin");
        var rider = c.join("bus_rider");
        c.setBalance(rider, 100_000);

        c.scenario("BUS-map-set", REFS, () -> {
            var first = register(c, admin, CITYHALL, cityhall);
            stand(c, rider, cityhall);
            var alone = c.commandAny(rider, "교통 목록", 5_000, "갈 수 있는 곳", "근처에서만", "없");
            register(c, admin, WORKSHOP, workshop);
            register(c, admin, FURNITURE, furniture);
            var lines = c.commandAny(rider, "교통 목록", 5_000, "갈 수 있는 곳");
            boolean ok = !Ctx.has(alone, WORKSHOP) && Ctx.has(lines, "(" + WORKSHOP + ")") && Ctx.has(lines, "(" + FURNITURE + ")")
                    && Ctx.has(lines, "500원");
            c.check("BUS-map-set", REFS, ok, "첫 등록 응답=" + first + ", 한 곳만 등록=" + alone + ", 세 곳 등록=" + lines);
        });

        c.scenario("BUS-no-cabin", REFS, () -> {
            stand(c, rider, cityhall);
            var before = Paid.of(c, rider);
            var queued = c.commandAny(rider, "교통 이용 " + FURNITURE, 5_000, "뒤에 와요");
            boolean middle = c.await(() -> near(rider, workshop), T);
            boolean last = c.await(() -> rider.saw("가구점앞에서 내렸어요"), T);
            boolean there = c.main(() -> near(rider, furniture));
            c.ticks(120); // 내린 뒤에는 다음 버스가 옮기지 않는다
            boolean stays = c.main(() -> near(rider, furniture));
            c.check("BUS-no-cabin", REFS, middle && last && there && stays && before.paid(c, rider, 1),
                    "대기=" + queued + ", 제작소앞 경유 " + middle + ", 하차 " + last + "/" + there + ", 하차 뒤 그대로 " + stays
                            + ", " + before.detail(c, rider));
        });

        c.scenario("BUS-cancel", REFS, () -> {
            var before = Paid.of(c, rider);
            afterDeparture(c, rider, cityhall, WORKSHOP);
            var cancelled = c.commandAny(rider, "교통 하차", 5_000, "대기를 취소");
            afterDeparture(c, rider, cityhall, WORKSHOP);
            c.run(() -> rider.player().teleport(cabin));
            boolean left = c.await(() -> rider.saw("정류장을 벗어나"), 5_000);
            c.ticks(200);
            c.check("BUS-cancel", REFS, Ctx.has(cancelled, "대기를 취소") && left && c.main(() -> near(rider, cabin))
                    && before.paid(c, rider, 0), "취소=" + cancelled + ", 이탈 취소 " + left + ", " + before.detail(c, rider));
        });

        register(c, admin, CABIN, cabin);

        c.scenario("BUS-cabin", REFS, () -> {
            stand(c, rider, cityhall);
            var before = Paid.of(c, rider);
            c.commandAny(rider, "교통 이용 " + FURNITURE, 5_000, "뒤에 와요");
            boolean inside = c.await(() -> near(rider, cabin), T);
            c.await(() -> rider.saw("버스를 탔어요"), 5_000);
            var bell = c.commandAny(rider, "교통 하차", 5_000, "하차 벨");
            boolean alighted = c.await(() -> rider.saw("제작소앞에서 내렸어요"), T);
            c.ticks(10);
            boolean there = c.main(() -> near(rider, workshop));
            c.check("BUS-cabin", REFS, inside && alighted && there && before.paid(c, rider, 1),
                    "객실 " + inside + ", 벨=" + bell + ", 제작소앞 하차 " + alighted + "/" + there + ", " + before.detail(c, rider));
        });

        c.scenario("BUS-quit", REFS, () -> {
            stand(c, rider, cityhall);
            var before = Paid.of(c, rider);
            c.commandAny(rider, "교통 이용 " + FURNITURE, 5_000, "뒤에 와요");
            boolean inside = c.await(() -> rider.saw("버스를 탔어요") && near(rider, cabin), T);
            c.run(rider::quit);
            c.ticks(140);
            var again = c.join("bus_rider");
            boolean back = c.await(() -> near(again, cityhall) || near(again, workshop), 10_000);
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

        c.scenario("BUS-lap", REFS, () -> {
            var bot = c.join("bus_lap");
            c.setBalance(bot, 100_000);
            stand(c, bot, cityhall);
            var before = Paid.of(c, bot);
            c.commandAny(bot, "교통 이용 " + FURNITURE, 5_000, "뒤에 와요");
            boolean inside = c.await(() -> bot.saw("버스를 탔어요") && near(bot, cabin), T);
            var changed = c.commandAny(bot, "교통 하차 " + CITYHALL, 5_000, "내릴 곳을 바꿨어요", "내릴 수 없어요");
            boolean home = c.await(() -> bot.saw("시청앞에서 내렸어요"), T);
            c.ticks(10);
            c.check("BUS-lap", REFS, inside && home && c.main(() -> near(bot, cityhall)) && before.paid(c, bot, 1),
                    "객실 " + inside + ", 내릴 곳 변경=" + changed + ", 한 바퀴 뒤 시청앞 하차 " + home + ", " + before.detail(c, bot));
            c.run(bot::quit);
        });

        c.scenario("BUS-reload", REFS, () -> {
            var bot = c.join("bus_reload");
            c.setBalance(bot, 100_000);
            stand(c, bot, cityhall);
            var before = Paid.of(c, bot);
            c.commandAny(bot, "교통 이용 " + FURNITURE, 5_000, "뒤에 와요");
            boolean inside = c.await(() -> bot.saw("버스를 탔어요") && near(bot, cabin), T);
            c.console("shktown reload locations " + Ctx.ADMIN_REASON);
            c.ticks(10);
            boolean keeps = c.main(() -> !bot.saw("노선이 바뀌어"));
            register(c, admin, "bus_police", ground(c, world, 520.5, 400.5));
            boolean told = c.await(() -> bot.saw("노선이 바뀌어"), 5_000);
            boolean stop = c.main(() -> near(bot, cityhall) || near(bot, workshop));
            c.check("BUS-reload", REFS, inside && keeps && told && stop && before.paid(c, bot, 1),
                    "객실 " + inside + ", 같은 설정 리로드는 계속 탐 " + keeps + ", 노선 변경 안내 " + told + ", 정류장 하차 " + stop + ", "
                            + before.detail(c, bot));
            c.run(bot::quit);
        });
        c.run(admin::quit);
    }

    /** 버스가 막 떠난 뒤에 대기를 시작한다: 취소를 확인하기 전에 버스가 와 버리지 않게 한다. */
    private static void afterDeparture(Ctx c, Bot bot, Location stop, String destination) {
        stand(c, bot, stop);
        for (int attempt = 0; attempt < 40; attempt++) {
            var lines = c.commandAny(bot, "교통 이용 " + destination, 5_000, "뒤에 와요");
            boolean enough = lines.stream().anyMatch(line -> line.matches(".*버스가 ([6-9]|1[0-9])초 뒤에 와요.*"));
            if (enough) {
                return;
            }
            c.commandAny(bot, "교통 하차", 3_000, "대기를 취소");
            c.ticks(10);
        }
        throw new IllegalStateException("대기 시간이 긴 버스를 잡지 못했다");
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
