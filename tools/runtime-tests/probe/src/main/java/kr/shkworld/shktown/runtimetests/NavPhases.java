package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.ph;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.bukkit.Location;
import org.bukkit.World;

/** 두 섬이 한 월드에 있을 때의 내비 목록과 안내 (NAV-REQ-006·007). PlaceholderAPI가 있는 workbench 단계 끝에서 부른다. */
final class NavPhases {
    private static final String REFS = "navigation.md NAV-REQ-006·007";
    /** navigation.yml island-border-x의 양쪽. */
    private static final double FIRST = -2230.5;
    private static final double SECOND = -2400.5;

    private NavPhases() {}

    static void run(Ctx c) {
        c.scenario("NAV-setup", REFS, () -> {
            var admin = c.join("nav_admin", "shktown.mapsetup", "shktown.admin", "shktown.transit.admin", "shktown.nav.admin");
            var p = c.join("nav_walker");
            var world = c.main(() -> admin.player().getWorld());
            TransitProbe.register(c, admin, "nav_mart", at(c, world, FIRST, 20));
            TransitProbe.register(c, admin, "nav_mart_2", at(c, world, FIRST + 60, 20));
            TransitProbe.register(c, admin, "nav_far", at(c, world, SECOND, 20));
            TransitProbe.register(c, admin, "bus_cityhall_west", at(c, world, FIRST, 40));
            TransitProbe.register(c, admin, "bus_univ_east", at(c, world, FIRST + 60, 40));
            TransitProbe.register(c, admin, "train_station", at(c, world, FIRST, 60));
            TransitProbe.register(c, admin, "building_01", at(c, world, FIRST, 80));
            TransitProbe.register(c, admin, "repair_station_1", at(c, world, FIRST + 10, 80));
            var healthFile = TransitProbe.data().resolve("health.yml");
            var health = Files.readString(healthFile, StandardCharsets.UTF_8);
            Files.writeString(healthFile, health.replace("  hospitals: []", "  hospitals: ['" + spot(world, FIRST, 100) + "', '"
                    + spot(world, FIRST + 60, 100) + "']"), StandardCharsets.UTF_8);
            c.console("shktown reload health " + Ctx.ADMIN_REASON);
            var file = TransitProbe.data().resolve("navigation.yml");
            var text = Files.readString(file, StandardCharsets.UTF_8);
            c.check("NAV-default", "기본 navigation.yml에 섬 경계가 있다", text.contains("island-border-x: -2278") && text.contains("\ncommon:"), "");
            // 현장 파일에는 새로 생긴 줄이 없다. 목적지 효과는 JAR 기본값으로 나와야 한다.
            var site = text.replaceAll("(?m)^destination-effect:\\R(?:[ ]+.*\\R)+", "");
            c.check("NAV-site-file", "시험용 현장 파일에 목적지 효과 설정이 없다",
                    text.contains("destination-effect:") && !site.contains("destination-effect:"), "");
            Files.writeString(file, site.replace("destinations: []", """
                    destinations:
                      - {id: mart, name: 마트, category: shop, sub: 식료품, ref: nav_mart}
                      - {id: far, name: 건너편 상점, category: shop, ref: nav_far}
                    """), StandardCharsets.UTF_8);
            c.console("shknav reload " + Ctx.ADMIN_REASON);
            c.ticks(20);

            go(c, p, at(c, world, FIRST, 0));
            var shops = list(c, p, "shop");
            var bus = list(c, p, "bus");
            var near = guide(c, p, "mart");
            go(c, p, at(c, world, FIRST + 60, 0));
            var other = guide(c, p, "mart");
            var busThere = list(c, p, "bus");
            c.check("NAV-island1", "1섬에서는 1섬 목적지만 나오고, 여러 곳인 상점은 가까운 한 곳이 한 줄로, 버스는 노선별 한 줄로 나온다",
                    shops.equals("1: mart|마트|식료품") && near.equals("mart") && other.equals("mart_2")
                            && bus.contains("01번 버스|시청역 서쪽") && bus.contains("route_north_loop") && busThere.contains("01번 버스|대학교"),
                    "상점=" + shops + " 버스=" + bus + " 옮긴 뒤 버스=" + busThere + " 안내=" + near + " → " + other);

            go(c, p, at(c, world, FIRST, 0));
            var places = list(c, p, "public");
            var buildings = list(c, p, "building");
            var hospital = guide(c, p, "hospital");
            go(c, p, at(c, world, FIRST + 60, 0));
            var otherHospital = guide(c, p, "hospital");
            c.check("NAV-common", "병원은 가까운 한 곳이 한 줄, 찍은 수리 스테이션과 건물도 나오고 찍지 않은 생산지는 나오지 않는다",
                    places.split("hospital", -1).length == 2 && places.contains("|상어중앙병원|") && places.contains("repair_station|수리 스테이션")
                            && !places.contains("site_mine") && buildings.startsWith("1: building_01|항구")
                            && hospital.equals("hospital") && otherHospital.equals("hospital_2"),
                    "공공=" + places + " 건물=" + buildings + " 병원=" + hospital + " → " + otherHospital);

            guide(c, p, "far");
            var viaStation = ph(c, p, "shktown_nav_target");
            go(c, p, at(c, world, SECOND, 0));
            var direct = ph(c, p, "shktown_nav_target");
            var shopsFar = list(c, p, "shop");
            var busFar = list(c, p, "bus");
            c.check("NAV-cross", "다른 섬으로 안내하면 지금 섬의 역을 가리키다가 경계를 넘으면 목적지를 가리키고 목록도 바뀐다",
                    viaStation.contains("기차역") && direct.equals("건너편 상점") && shopsFar.startsWith("1: far|") && busFar.startsWith("0:"),
                    "1섬=" + viaStation + " 2섬=" + direct + " 상점=" + shopsFar + " 버스=" + busFar);
            c.command(p, "내비 취소", null, 300);

            var watcher = c.join("nav_watcher");
            go(c, watcher, at(c, world, FIRST, 2));
            go(c, p, at(c, world, FIRST, 60));
            guide(c, p, "mart");
            int far = fireworks(c, p);
            go(c, p, at(c, world, FIRST, 0));
            int close = fireworks(c, p);
            p.titles.clear();
            c.command(p, "내비 취소", null, 300);
            int cancelled = fireworks(c, p);
            boolean silent = p.titles.isEmpty();
            guide(c, p, "mart");
            go(c, p, at(c, world, FIRST, 18));
            boolean titled = c.await(() -> p.titles.contains("목적지 도착") && p.titles.contains("마트"), 5_000);
            int after = fireworks(c, p);
            c.check("NAV-effect", "목적지 효과는 가까이 간 본인에게만 보이고 취소하거나 도착하면 멈춘다. 도착 제목은 도착했을 때만 나온다",
                    far == 0 && close > 0 && cancelled == 0 && silent && titled && after == 0 && watcher.fireworks.get() == 0,
                    "40칸=" + far + " 20칸=" + close + " 취소 뒤=" + cancelled + " 도착 뒤=" + after + " 옆 사람=" + watcher.fireworks.get()
                            + " 제목=" + p.titles + " 취소 때 제목 없음=" + silent);
            Files.writeString(file, text, StandardCharsets.UTF_8);
            Files.writeString(healthFile, health, StandardCharsets.UTF_8);
            c.console("shktown reload health " + Ctx.ADMIN_REASON);
            c.console("shknav reload " + Ctx.ADMIN_REASON);
            c.ticks(20);
        });
    }

    /** taxi-map: 1섬에서 휴대폰 내비 앱의 분류 단추를 모두 눌러, 2섬 목적지가 목록에 없고 1섬 상점은 단추로 안내되는지 본다. */
    static void phone(Ctx c) {
        c.scenario("NAV-phone-island1", "프리알파 재검증 13", () -> {
            var admin = c.join("nav_admin", "shktown.mapsetup", "shktown.admin", "shktown.transit.admin");
            var world = c.main(() -> admin.player().getWorld());
            TransitProbe.register(c, admin, "nav_mart", at(c, world, FIRST, 20));
            TransitProbe.register(c, admin, "nav_far", at(c, world, SECOND, 20));
            var file = TransitProbe.data().resolve("navigation.yml");
            var text = Files.readString(file, StandardCharsets.UTF_8);
            Files.writeString(file, text.replace("destinations: []", """
                    destinations:
                      - {id: mart, name: 마트, category: shop, sub: 식료품, ref: nav_mart}
                      - {id: far, name: 건너편 상점, category: shop, ref: nav_far}
                      - {id: far_stop, name: 건너편 정류장, category: bus, ref: nav_far}
                      - {id: far_station, name: 건너편 기차역, category: train, ref: nav_far}
                      - {id: far_delivery, name: 건너편 납품, category: delivery, ref: nav_far}
                      - {id: far_place, name: 건너편 도축장, category: public, ref: nav_far}
                    """), StandardCharsets.UTF_8);
            c.console("shknav reload " + Ctx.ADMIN_REASON);
            c.ticks(20);
            var p = c.join("nav_phone");
            c.ticks(40);
            go(c, p, at(c, world, SECOND, 0));
            var there = apps(c, p);
            go(c, p, at(c, world, FIRST, 0));
            var here = apps(c, p);
            PlayedScreenPhases.open(c, p, "shk-phone");
            PlayedScreenPhases.tap(c, p, 44, 123);
            PlayedScreenPhases.tap(c, p, 56, 108);
            boolean listed = c.await(() -> WorkbenchScenePhases.spotNow(c, p, 12, 72), 5_000);
            var shops = PlayedScreenPhases.texts(c, p) + " 수=" + ph(c, p, "shktown_nav_shop_count") + " 자리="
                    + c.main(() -> p.player().getLocation().toVector().toString());
            if (listed) {
                PlayedScreenPhases.tap(c, p, 12, 72);
            }
            boolean guided = c.await(() -> ph(c, p, "shktown_nav_target_id").equals("mart"), 5_000);
            Files.writeString(file, text, StandardCharsets.UTF_8);
            c.check("NAV-phone-island1", "1섬에서는 2섬 목적지가 앱의 어느 분류에도 없다 (2섬에서는 보인다)", here.contains("마트") && !here.contains("건너편")
                    && there.contains("건너편 상점") && there.contains("건너편 도축장") && !there.contains("마트") && guided,
                    "1섬=" + here + " / 2섬=" + there + " / 상점 목록=" + shops + " / 마트 단추로 안내=" + guided);
        });
    }

    /** 내비 앱의 아홉 분류를 차례로 눌러 보이는 글. */
    private static String apps(Ctx c, Bot p) {
        var all = new java.util.ArrayList<String>();
        PlayedScreenPhases.open(c, p, "shk-phone");
        PlayedScreenPhases.tap(c, p, 44, 123);
        for (int y : new int[] {84, 108, 132}) {
            for (int x : new int[] {12, 56, 100}) {
                PlayedScreenPhases.tap(c, p, x, y);
                all.addAll(PlayedScreenPhases.texts(c, p));
                PlayedScreenPhases.tap(c, p, 12, 52);
            }
        }
        PlayedScreenPhases.leave(c, p);
        return all.toString();
    }

    private static Location at(Ctx c, World world, double x, double z) {
        c.run(() -> world.getChunkAt((int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4));
        return TransitProbe.ground(c, world, x, z);
    }

    private static String spot(World world, double x, double z) {
        return world.getName() + "," + x + ",-60," + z;
    }

    private static void go(Ctx c, Bot p, Location to) {
        c.run(() -> p.player().teleport(to));
        c.ticks(5);
    }

    /** 지금부터 2초 동안 받은 폭죽 파티클 수. */
    private static int fireworks(Ctx c, Bot p) {
        c.ticks(5);
        p.fireworks.set(0);
        c.ticks(40);
        return p.fireworks.get();
    }

    /** 안내를 시작하고 고른 목적지 ID를 돌려준다. */
    private static String guide(Ctx c, Bot p, String id) {
        c.command(p, "내비 " + id, null, 500);
        return ph(c, p, "shktown_nav_target_id");
    }

    /** "개수: id|이름|설명, …" */
    private static String list(Ctx c, Bot p, String category) {
        var count = ph(c, p, "shktown_nav_" + category + "_count");
        var text = new StringBuilder(count + ": ");
        for (int i = 1; i <= Integer.parseInt(count); i++) {
            var row = "shktown_nav_" + category + "_" + i + "_";
            text.append(i > 1 ? ", " : "").append(ph(c, p, row + "id")).append('|').append(ph(c, p, row + "name")).append('|')
                    .append(ph(c, p, row + "sub"));
        }
        return text.toString().strip();
    }
}
