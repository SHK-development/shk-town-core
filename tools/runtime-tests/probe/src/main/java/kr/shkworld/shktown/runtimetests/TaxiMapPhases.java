package kr.shkworld.shktown.runtimetests;

import de.flyingfinger.glyphwork.api.Click;
import de.flyingfinger.glyphwork.api.Glyphwork;
import de.flyingfinger.glyphwork.api.Hitbox;
import de.flyingfinger.glyphwork.api.Label;
import de.flyingfinger.glyphwork.api.Scene;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;

/**
 * 택시 약도 화면 (transit.md TRANSIT-REQ-071). 실제 Glyphwork와 서버 저장소의 그림으로 화면을 열고, 화면에 놓인 클릭 영역의 동작을
 * 그대로 불러 섬 전체 → 구역 → 요금 확인 → 결제까지 간다. 약도 파일은 샌드박스 좌표에 맞춘 것을 쓰고 끝나면 되돌린다.
 *
 * <ul>
 *   <li>TAXIMAP-open: 휴대폰에서 일반 택시를 고르면 약도가 열리고 세 분류·구역 확대가 오류 없이 대화창으로 나간다.</li>
 *   <li>TAXIMAP-fare: 확인 화면을 연 뒤 요금이 바뀌면 내지 않고 새 요금을 다시 보이며, 다시 누르면 보인 금액만 낸다.</li>
 *   <li>TAXIMAP-away: 확인 화면을 연 뒤 다른 승강장으로 가서 누르면 내지 않고 닫는다.</li>
 *   <li>TAXIMAP-funds: 돈이 부족하면 표식과 결제 단추를 누를 수 없다.</li>
 *   <li>TAXIMAP-refund: 결제한 뒤 도착 지점이 막혀 이동하지 못하면 돌려받고, 재사용 대기 없이 다시 고를 수 있다.</li>
 *   <li>TAXIMAP-fallback: 약도에 나오지 않는 목적지가 있거나 파일이 없으면 목록을 연다.</li>
 * </ul>
 * 한계: 좌표대로 보이는지, 글자 모양, 툴팁, 마우스 클릭은 실제 클라이언트에서 본다.
 */
final class TaxiMapPhases {
    private static final String REFS = "transit.md TRANSIT-REQ-071";
    private static final String SCENE = "shktown-taxi-map";
    /** 출발 (400.5, 800.5) → 건물 (430.5, 840.5): 기본요금 + 1블록당 10원 x 70. */
    private static final long FARE = 4_500 + 10 * 70;
    private static final int PAY_X = 104;
    private static final int PAY_Y = 188;
    private static final String MAP = """
            island: island1
            overview: {image: taxi_map/overview, view: [300, 700, 600, 1000]}
            bus: {image: taxi_map/bus, view: [300, 700, 600, 1000]}
            bus-legend: '시험'
            zones:
              - {key: port, name: "북부구역", range: [300, 700, 450, 1000], image: taxi_map/zone_port, view: [300, 700, 450, 1000]}
              - {key: station, name: "기차역", range: [450, 700, 600, 1000], image: taxi_map/zone_station, view: [450, 700, 600, 1000]}
            route-markers: {north_loop: taxi_map/marker_bus_north, south_loop: taxi_map/marker_bus_south}
            """;

    private TaxiMapPhases() {
    }

    static String run(Ctx c) throws IOException {
        var plugins = Bukkit.getPluginManager().getPlugin("SHKTown").getDataFolder().toPath().getParent();
        var map = plugins.resolve("Glyphwork/images/taxi_map/map.yml");
        var transit = plugins.resolve("SHKTown/transit.yml");
        byte[] mapBefore = Files.exists(map) ? Files.readAllBytes(map) : null;
        byte[] transitBefore = Files.readAllBytes(transit);
        var problems = new Problems();
        var logger = Bukkit.getPluginManager().getPlugin("Glyphwork").getLogger();
        logger.addHandler(problems);
        try {
            Files.writeString(map, MAP);
            scenarios(c, map, transit, problems);
        } finally {
            logger.removeHandler(problems);
            Files.write(transit, transitBefore);
            if (mapBefore == null) {
                Files.delete(map);
            } else {
                Files.write(map, mapBefore);
            }
        }
        return "stop";
    }

    private static void scenarios(Ctx c, Path map, Path transit, Problems problems) {
        World world = c.main(() -> Bukkit.getWorlds().getFirst());
        var stand = TransitProbe.ground(c, world, 400.5, 800.5);
        var other = TransitProbe.ground(c, world, 500.5, 900.5);
        var building = TransitProbe.ground(c, world, 430.5, 840.5);
        var admin = c.join("map_admin", "shktown.mapsetup", "shktown.admin", "shktown.transit.admin");
        TransitProbe.register(c, admin, "taxi_cabin_1", TransitProbe.ground(c, world, 400.5, 700.5));
        TransitProbe.register(c, admin, "taxi_cabin_2", TransitProbe.ground(c, world, 408.5, 700.5));
        TransitProbe.register(c, admin, "taxi_cabin_row2", TransitProbe.ground(c, world, 400.5, 708.5));
        TransitProbe.register(c, admin, "taxi_01", stand);
        TransitProbe.register(c, admin, "taxi_02", other);
        TransitProbe.register(c, admin, "building_01", building);
        reload(c);
        var name = building(c);

        c.scenario("TAXIMAP-open", REFS, () -> {
            var bot = c.join("map_open");
            c.setBalance(bot, 100_000);
            TransitProbe.stand(c, bot, stand);
            boolean clicked = open(c, bot);
            var island = shown(c, bot, "택시");
            int before = bot.dialogs;
            boolean stands = press(c, bot, at(88, 27)) && shown(c, bot, "택시");
            boolean bus = press(c, bot, at(168, 27)) && shown(c, bot, "시험");
            boolean back = press(c, bot, at(8, 27)) && press(c, bot, tooltip("북부구역")) && shown(c, bot, "북부구역");
            boolean mark = c.main(() -> hit(bot, tooltip(name)) != null);
            c.ticks(20);
            int sent = bot.dialogs - before;
            c.check("TAXIMAP-open", REFS, clicked && island && stands && bus && back && mark && sent >= 4 && problems.lines.isEmpty(),
                    "고르기 " + clicked + ", 섬 전체 " + island + ", 승강장 " + stands + ", 버스 " + bus + ", 구역 " + back + ", 건물 표식 " + mark
                            + ", 보낸 대화창 " + sent + ", Glyphwork 경고 " + problems.lines);
            c.run(bot::quit);
        });

        c.scenario("TAXIMAP-back", REFS, () -> {
            var bot = c.join("map_back");
            c.setBalance(bot, 100_000);
            boolean asked = confirmScreen(c, bot, stand, name);
            boolean again = press(c, bot, at(8, 188)) && c.await(() -> hit(bot, tooltip(name)) != null && hit(bot, at(PAY_X, PAY_Y)) == null, 5_000);
            boolean whole = press(c, bot, at(176, 5))
                    && c.await(() -> hit(bot, tooltip("북부구역")) != null && hit(bot, tooltip(name)) == null, 5_000);
            boolean stands = press(c, bot, at(88, 27)) && press(c, bot, tooltip("기차역")); // 다른 승차장(500, 900)이 있는 구역
            boolean mark = stands && c.await(() -> hit(bot, tooltip("항구정문")) != null, 5_000); // taxi_02
            boolean standAsked = mark && press(c, bot, tooltip("항구정문")) && c.await(() -> hit(bot, at(PAY_X, PAY_Y)) != null, 5_000);
            c.check("TAXIMAP-back", REFS, asked && again && whole && standAsked && c.balance(bot) == 100_000,
                    "확인 화면 " + asked + ", 다시 고르기 " + again + ", 전체 지도 " + whole + ", 승차장 표식 " + mark + ", 승차장 확인 화면 " + standAsked
                            + ", 잔액 " + c.balance(bot));
            c.run(bot::quit);
        });

        c.scenario("TAXIMAP-fare", REFS, () -> {
            var bot = c.join("map_fare");
            c.setBalance(bot, 100_000);
            boolean asked = confirmScreen(c, bot, stand, name) && shown(c, bot, won(FARE));
            var shipped = Files.readString(transit);
            var raised = shipped.replaceFirst("base-fare: 4500", "base-fare: 6000");
            Files.writeString(transit, raised);
            reload(c);
            boolean pressed = press(c, bot, at(PAY_X, PAY_Y));
            c.ticks(40);
            boolean unpaid = c.balance(bot) == 100_000 && c.main(() -> TransitProbe.near(bot, stand));
            boolean again = shown(c, bot, won(FARE + 1_500));
            // 같은 틱에 두 번 눌러도 한 번만 낸다
            c.run(() -> {
                var pay = hit(bot, at(PAY_X, PAY_Y));
                pay.onClick().accept(click(bot));
                pay.onClick().accept(click(bot));
            });
            boolean there = c.await(() -> bot.saw("에 도착했습니다") && TransitProbe.near(bot, building), 15_000);
            c.ticks(40);
            double paid = 100_000 - c.balance(bot);
            boolean closed = c.main(() -> scene(bot) == null);
            Files.writeString(transit, shipped);
            reload(c);
            c.check("TAXIMAP-fare", REFS, asked && !raised.equals(shipped) && pressed && unpaid && again && there && paid == FARE + 1_500 && closed,
                    "확인 화면 요금 " + asked + ", 요금이 바뀌면 내지 않음 " + unpaid + ", 새 요금 표시 " + again + ", 도착 " + there + ", 낸 돈 " + paid
                            + ", 화면 닫힘 " + closed);
            c.run(bot::quit);
        });

        c.scenario("SCREEN-faint", "프리알파 결과 75", () -> {
            var bot = c.join("map_faint", "shktown.admin", "shktown.vitals.admin");
            c.setBalance(bot, 100_000);
            boolean asked = confirmScreen(c, bot, stand, name);
            var pay = c.main(() -> hit(bot, at(PAY_X, PAY_Y)));
            c.run(bot::take);
            HealthPhases.set(c, bot, "health", 0);
            boolean down = c.await(() -> bot.player().getPose() == org.bukkit.entity.Pose.SWIMMING, 5_000);
            boolean closed = c.main(() -> Glyphwork.get().openScene(bot.player()) == null);
            // 닫히기 직전에 누른 것이 늦게 도착한 경우
            c.run(() -> pay.onClick().accept(click(bot)));
            c.ticks(60);
            double balance = c.balance(bot);
            boolean stayed = c.main(() -> TransitProbe.near(bot, stand));
            // 화면 단추가 부르는 명령은 명령 이벤트를 거치지 않는다. 그 명령으로 화면이 다시 열려도 다음 틱에 닫힌다
            c.run(() -> bot.player().performCommand("교통 택시 일반"));
            c.ticks(40);
            boolean again = c.main(() -> Glyphwork.get().openScene(bot.player()) != null);
            c.check("SCREEN-faint", "기절하는 순간 열려 있던 화면이 닫히고, 늦게 온 결제도 되지 않으며, 다시 열리지 않는다",
                    asked && down && closed && balance == 100_000 && stayed && !again,
                    "화면=" + asked + " 기절=" + down + " 닫힘=" + closed + " 잔액=" + balance + " 제자리=" + stayed + " 다시 열림=" + again);
            c.run(bot::quit);
        });

        c.scenario("TAXIMAP-away", REFS, () -> {
            var bot = c.join("map_away");
            c.setBalance(bot, 100_000);
            boolean asked = confirmScreen(c, bot, stand, name);
            TransitProbe.stand(c, bot, other);
            boolean pressed = press(c, bot, at(PAY_X, PAY_Y));
            boolean told = c.await(() -> bot.saw("부를 수 있는 곳에서 멀어졌습니다"), 5_000);
            c.ticks(40);
            boolean kept = c.balance(bot) == 100_000 && c.main(() -> TransitProbe.near(bot, other) && scene(bot) == null);
            c.check("TAXIMAP-away", REFS, asked && pressed && told && kept, "확인 화면 " + asked + ", 안내 " + told + ", 결제·이동 없이 닫힘 " + kept);
            c.run(bot::quit);
        });

        c.scenario("TAXIMAP-funds", REFS, () -> {
            var bot = c.join("map_funds");
            c.setBalance(bot, FARE - 1);
            boolean zone = openZone(c, bot, stand);
            boolean blocked = c.main(() -> hit(bot, tooltip(name)) == null);
            c.setBalance(bot, FARE);
            boolean asked = confirmScreen(c, bot, stand, name);
            c.setBalance(bot, FARE - 1);
            boolean pressed = press(c, bot, at(PAY_X, PAY_Y));
            c.ticks(40);
            boolean kept = c.balance(bot) == FARE - 1 && c.main(() -> TransitProbe.near(bot, stand) && hit(bot, at(PAY_X, PAY_Y)) == null);
            c.check("TAXIMAP-funds", REFS, zone && blocked && asked && pressed && kept, "구역 " + zone + ", 부족하면 표식을 누를 수 없음 " + blocked
                    + ", 확인 뒤 부족해지면 내지 않고 단추를 막음 " + kept);
            c.run(bot::quit);
        });

        c.scenario("TAXIMAP-refund", REFS, () -> {
            var bot = c.join("map_refund");
            c.setBalance(bot, 100_000);
            boolean asked = confirmScreen(c, bot, stand, name);
            TransitProbe.fill(c, building, Material.STONE);
            boolean pressed = press(c, bot, at(PAY_X, PAY_Y));
            boolean told = c.await(() -> bot.saw("모두 돌려드렸습니다"), 15_000);
            c.ticks(40);
            boolean refunded = c.balance(bot) == 100_000 && c.main(() -> TransitProbe.near(bot, stand));
            TransitProbe.fill(c, building, Material.AIR);
            boolean retry = confirmScreen(c, bot, stand, name) && press(c, bot, at(PAY_X, PAY_Y))
                    && c.await(() -> bot.saw("에 도착했습니다") && TransitProbe.near(bot, building), 15_000);
            c.ticks(40);
            double paid = 100_000 - c.balance(bot);
            c.check("TAXIMAP-refund", REFS, asked && pressed && told && refunded && retry && paid == FARE, "확인 화면 " + asked + ", 환불 안내 "
                    + told + ", 잔액·위치 그대로 " + refunded + ", 바로 다시 이용 " + retry + ", 낸 돈 " + paid);
            c.run(bot::quit);
        });

        c.scenario("TAXIMAP-fallback", REFS, () -> {
            var bot = c.join("map_fallback");
            c.setBalance(bot, 100_000);
            // 건물이 어느 구역에도 들지 않게 한다
            Files.writeString(map, MAP.replace("range: [300, 700, 450, 1000]", "range: [300, 700, 410, 1000]"));
            boolean outside = list(c, bot, stand);
            Files.delete(map);
            boolean missing = list(c, bot, stand);
            Files.writeString(map, MAP);
            reload(c);
            boolean restored = openZone(c, bot, stand);
            c.check("TAXIMAP-fallback", REFS, outside && missing && restored, "구역 밖 건물이면 목록 " + outside + ", 파일이 없으면 목록 " + missing
                    + ", 되돌리고 다시 읽으면 약도 " + restored);
            c.run(bot::quit);
        });
        c.run(admin::quit);
        NavPhases.phone(c, admin);
    }

    private static void reload(Ctx c) {
        c.console("shktown reload transit " + Ctx.ADMIN_REASON);
        c.ticks(20);
    }

    /** 다시 읽은 뒤 택시를 고르면 약도가 아니라 목록(메뉴 화면이나 채팅)이 나온다. */
    private static boolean list(Ctx c, Bot bot, Location stand) {
        reload(c);
        c.run(() -> Glyphwork.get().close(bot.player()));
        TransitProbe.stand(c, bot, stand);
        c.run(bot::take);
        return open(c, bot) && c.await(() -> bot.saw("항구정문") || Glyphwork.get().openScene(bot.player()) != null, 5_000)
                && c.main(() -> scene(bot) == null);
    }

    /** 휴대폰에서 일반 택시를 고른다. */
    private static boolean open(Ctx c, Bot bot) {
        c.run(() -> bot.player().performCommand("교통 택시 일반"));
        return true;
    }

    private static boolean openZone(Ctx c, Bot bot, Location stand) {
        TransitProbe.stand(c, bot, stand);
        return open(c, bot) && shown(c, bot, "택시") && press(c, bot, tooltip("북부구역")) && shown(c, bot, "북부구역");
    }

    private static boolean confirmScreen(Ctx c, Bot bot, Location stand, String name) {
        return openZone(c, bot, stand) && press(c, bot, tooltip(name)) && c.main(() -> hit(bot, at(PAY_X, PAY_Y)) != null);
    }

    private static String building(Ctx c) {
        return c.main(() -> org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(new java.io.File(
                Bukkit.getPluginManager().getPlugin("SHKTown").getDataFolder(), "transit.yml")).getMapList("taxi.buildings").stream()
                .filter(entry -> "building_01".equals(entry.get("ref"))).map(entry -> String.valueOf(entry.get("name"))).findFirst().orElseThrow());
    }

    private static String won(long amount) {
        return String.format("%,d", amount);
    }

    private static Scene scene(Bot bot) {
        var scene = Glyphwork.get().openScene(bot.player());
        return scene != null && scene.id().equals(SCENE) ? scene : null;
    }

    /** 약도 화면에 이 글자가 있는가. */
    private static boolean shown(Ctx c, Bot bot, String text) {
        return c.await(() -> scene(bot) != null && scene(bot).elements().stream()
                .anyMatch(element -> element instanceof Label label && label.text().apply(click(bot)).contains(text)), 5_000);
    }

    private static Predicate<Hitbox> at(int x, int y) {
        return hitbox -> hitbox.x() == x && hitbox.y() == y;
    }

    private static Predicate<Hitbox> tooltip(String text) {
        return hitbox -> hitbox.tooltip() != null
                && PlainTextComponentSerializer.plainText().serialize(hitbox.tooltip().apply(null)).contains(text);
    }

    /** 누를 수 있는 클릭 영역. 설명만 있는 것은 찾지 않는다. */
    private static Hitbox hit(Bot bot, Predicate<Hitbox> which) {
        var scene = scene(bot);
        return scene == null ? null : scene.elements().stream().filter(Hitbox.class::isInstance).map(Hitbox.class::cast)
                .filter(hitbox -> hitbox.onClick() != null && which.test(hitbox)).findFirst().orElse(null);
    }

    private static boolean press(Ctx c, Bot bot, Predicate<Hitbox> which) {
        return c.main(() -> {
            var hitbox = hit(bot, which);
            if (hitbox != null) {
                hitbox.onClick().accept(click(bot));
            }
            return hitbox != null;
        });
    }

    /** 약도가 쓰는 것(player, close)만 있는 클릭. */
    private static Click click(Bot bot) {
        return (Click) Proxy.newProxyInstance(TaxiMapPhases.class.getClassLoader(), new Class<?>[] {Click.class}, (proxy, method, args) ->
                switch (method.getName()) {
                    case "player" -> bot.player();
                    case "close" -> {
                        Glyphwork.get().close(bot.player());
                        yield null;
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    /** Glyphwork가 남긴 경고와 오류. */
    private static final class Problems extends Handler {
        private final List<String> lines = new CopyOnWriteArrayList<>();

        @Override
        public void publish(LogRecord line) {
            if (line.getLevel().intValue() >= Level.WARNING.intValue()) {
                lines.add(line.getMessage() + (line.getThrown() == null ? "" : " " + line.getThrown()));
            }
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    }
}
