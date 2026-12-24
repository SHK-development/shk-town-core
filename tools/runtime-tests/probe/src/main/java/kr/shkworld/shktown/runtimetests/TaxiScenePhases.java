package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.TransitProbe.detail;
import static kr.shkworld.shktown.runtimetests.TransitProbe.ended;
import static kr.shkworld.shktown.runtimetests.TransitProbe.near;
import static kr.shkworld.shktown.runtimetests.TransitProbe.register;
import static kr.shkworld.shktown.runtimetests.TransitProbe.stand;
import static kr.shkworld.shktown.runtimetests.TransitProbe.trips;

import org.bukkit.Location;
import org.bukkit.WeatherType;
import org.bukkit.entity.ItemDisplay;

/**
 * 택시 뒷좌석 연출 (transit.yml taxi.scene). {@link TaxiTrainPhases}가 지은 칸을 다 본 뒤 하늘에 자리를 등록하고 부른다.
 *
 * <ul>
 *   <li>SCENE-ride: 좌석에 앉아 눈이 정한 자리에 오고, 웅크려도 내려지지 않으며, 남에게는 모델이 보이지 않는다. 도착하면 남는 엔티티가 없다.</li>
 *   <li>SCENE-lost: 좌석이 사라지면 다시 앉히고, 되풀이되면 부른 곳으로 돌려보내고 환불한다.</li>
 *   <li>SCENE-quit: 접속을 끊으면 엔티티를 치우고 다음 접속 때 부른 곳으로 온다.</li>
 *   <li>SCENE-faint: 타고 있다가 기절해도 떨어지지 않고 기절한 채 부른 곳으로 돌아와 환불받는다. 그 뒤의 텔레포트는 막힌다.</li>
 *   <li>SCENE-cancel: 어두워지는 동안 움직여 취소해도 하늘로 가지 않는다.</li>
 *   <li>SCENE-preview: 시험 운행은 요금 없이 23초 뒤 원래 자리로 돌아온다.</li>
 * </ul>
 * 한계: 어두워지는 화면과 모델, 흐르는 거리의 모습은 실제 클라이언트에서 본다.
 */
final class TaxiScenePhases {
    private static final String REFS = "transit.yml taxi.scene";
    /** 좌석 1, 차 안 1, 먼 풍경 1, 거리 3, 옆 차로의 차 세 줄에 3씩. */
    private static final int ENTITIES = 15;

    private TaxiScenePhases() {
    }

    static void run(Ctx c, Bot admin, Location stand, Location building, long fare) {
        var base = new Location(stand.getWorld(), 400.5, 200, 1200.5);
        register(c, admin, "taxi_scene_1", base);
        stand(c, admin, stand.clone().add(1, 0, 0));

        c.scenario("SCENE-ride", REFS, () -> {
            // 대조: 다른 탈것에서는 웅크리면 내려진다
            var control = c.join("ts_control");
            stand(c, control, stand);
            var other = c.main(() -> {
                var seat = stand.getWorld().spawn(stand, ItemDisplay.class);
                seat.addPassenger(control.player());
                control.player().setSneaking(true);
                return seat;
            });
            c.ticks(20);
            boolean leaves = c.main(() -> !control.player().isInsideVehicle());
            c.run(other::remove);
            c.run(control::quit);

            var bot = caller(c, "ts_ride", stand);
            c.run(() -> base.getWorld().setStorm(true));
            boolean seated = TaxiTrainPhases.call(c, bot, "building_01") && c.await(() -> bot.player().isInsideVehicle(), 8_000);
            var eye = c.main(() -> bot.player().getEyeLocation().subtract(base).toVector());
            boolean placed = Math.abs(eye.getX() + 0.6) < 0.05 && Math.abs(eye.getY() - 1.55) < 0.05 && Math.abs(eye.getZ() + 0.02) < 0.05;
            int made = displays(c, base);
            boolean clear = c.main(() -> bot.player().getPlayerWeather() == WeatherType.CLEAR && admin.player().getPlayerWeather() == null);
            boolean hidden = c.main(() -> base.getWorld().getNearbyEntitiesByType(ItemDisplay.class, base, 8).stream()
                    .noneMatch(display -> admin.player().canSee(display) || !bot.player().canSee(display)));
            c.run(() -> bot.player().setSneaking(true));
            c.ticks(20);
            boolean stayed = c.main(() -> bot.player().isInsideVehicle());
            boolean there = c.await(() -> bot.saw("에 도착했습니다") && near(bot, building), 10_000);
            boolean paid = ended(c, bot, "TAXI COMPLETED " + fare + " 0 " + fare / 2, 100_000, fare);
            c.ticks(5);
            int left = displays(c, base);
            boolean out = c.main(() -> !bot.player().isInsideVehicle());
            boolean rain = c.main(() -> bot.player().getPlayerWeather() == null);
            c.run(() -> base.getWorld().setStorm(false));
            c.check("SCENE-ride", REFS, leaves && seated && placed && made == ENTITIES && hidden && clear && rain && stayed && there && paid && out && left == 0,
                    "대조(다른 탈것은 내려짐) " + leaves + ", 앉음 " + seated + ", 눈 " + eye + ", 엔티티 " + made + ", 남에게 안 보임 " + hidden + ", 비 올 때 승객만 맑음 " + clear + "/내린 뒤 원래 날씨 " + rain + ", 웅크려도 유지 " + stayed + ", 도착 " + there + "/내림 "
                            + out + ", 남은 엔티티 " + left + ", " + detail(c, bot, 100_000));
            c.run(bot::quit);
        });

        c.scenario("SCENE-lost", REFS, () -> {
            var bot = caller(c, "ts_lost", stand);
            boolean seated = TaxiTrainPhases.call(c, bot, "building_01") && c.await(() -> bot.player().isInsideVehicle(), 8_000);
            int again = 0;
            for (int i = 0; i < 4; i++) {
                var lost = c.main(() -> {
                    var seat = bot.player().getVehicle();
                    if (seat != null) {
                        seat.remove();
                    }
                    return seat;
                });
                // 사라진 좌석에 남아 있는 것과 새 좌석에 앉은 것을 구분한다
                again += lost != null && c.await(() -> {
                    var seat = bot.player().getVehicle();
                    return seat != null && !seat.equals(lost);
                }, 1_000) ? 1 : 0;
            }
            boolean told = c.await(() -> bot.saw("모두 돌려드렸습니다"), 5_000);
            boolean back = c.await(() -> near(bot, stand), 5_000);
            boolean refunded = ended(c, bot, "TAXI FAILED " + fare + " " + fare + " 0", 100_000, 0);
            c.ticks(5);
            int left = displays(c, base);
            c.check("SCENE-lost", REFS, seated && again == 3 && told && back && refunded && left == 0, "앉음 " + seated + ", 다시 앉힘 " + again
                    + ", 환불 안내 " + told + ", 부른 곳 " + back + ", 남은 엔티티 " + left + ", " + detail(c, bot, 100_000));
            c.run(bot::quit);
        });

        c.scenario("SCENE-quit", REFS, () -> {
            var bot = caller(c, "ts_quit", stand);
            boolean seated = TaxiTrainPhases.call(c, bot, "building_01") && c.await(() -> bot.player().isInsideVehicle(), 8_000);
            c.run(bot::quit);
            c.ticks(5);
            int left = displays(c, base);
            var back = c.join("ts_quit");
            boolean origin = c.await(() -> near(back, stand) && back.saw("접속이 끊겨 밖으로"), 10_000);
            c.check("SCENE-quit", REFS, seated && left == 0 && origin, "앉음 " + seated + ", 남은 엔티티 " + left + ", 부른 곳 " + origin);
            c.run(back::quit);
        });

        c.scenario("SCENE-faint", REFS, () -> {
            var bot = caller(c, "ts_faint", stand);
            boolean seated = TaxiTrainPhases.call(c, bot, "building_01") && c.await(() -> bot.player().isInsideVehicle(), 8_000);
            c.console("shkvitals set ts_faint health 0");
            boolean told = c.await(() -> bot.saw("모두 돌려드렸습니다"), 5_000);
            boolean back = c.await(() -> near(bot, stand), 5_000);
            boolean refunded = ended(c, bot, "TAXI FAILED " + fare + " " + fare + " 0", 100_000, 0);
            boolean held = c.main(() -> !bot.player().teleport(stand.clone().add(20, 0, 0)) && near(bot, stand));
            int left = displays(c, base);
            c.check("SCENE-faint", REFS, seated && told && back && refunded && held && left == 0, "앉음 " + seated
                    + ", 환불 안내 " + told + ", 부른 곳 " + back + ", 기절한 채라 그 뒤 텔레포트는 막힘 " + held + ", 남은 엔티티 " + left
                    + ", " + detail(c, bot, 100_000));
            c.run(bot::quit);
        });

        c.scenario("SCENE-cancel", REFS, () -> {
            var bot = caller(c, "ts_cancel", stand);
            boolean called = TaxiTrainPhases.call(c, bot, "building_01");
            c.ticks(48); // 60틱 뒤에 타고 40틱부터 어두워진다
            var away = stand.clone().add(12, 0, 0);
            stand(c, bot, away);
            c.ticks(40);
            boolean stays = c.main(() -> near(bot, away) && !bot.player().isInsideVehicle());
            int left = displays(c, base);
            c.check("SCENE-cancel", REFS, called && stays && left == 0 && c.balance(bot) == 100_000, "호출 " + called + ", 그 자리 " + stays
                    + ", 남은 엔티티 " + left + ", 잔액 " + c.balance(bot));
            c.run(bot::quit);
        });

        c.scenario("SCENE-preview", REFS, () -> {
            var origin = stand.clone().add(30, 0, 0);
            stand(c, admin, origin);
            c.command(admin, "shktransit cabin 밤", null, 300);
            boolean seated = c.await(() -> admin.player().isInsideVehicle(), 8_000);
            boolean night = c.main(() -> admin.player().getPlayerTime() % 24_000 >= 13_000);
            long began = System.currentTimeMillis();
            boolean back = c.await(() -> admin.saw("시험 운행을 마쳤습니다") && near(admin, origin), 30_000);
            long rode = System.currentTimeMillis() - began;
            c.ticks(5);
            boolean clean = c.main(() -> base.getWorld().getEntitiesByClass(ItemDisplay.class).stream()
                    .noneMatch(display -> display.getLocation().getY() > 150));
            boolean day = c.main(() -> admin.player().isPlayerTimeRelative() && admin.player().getPlayerTimeOffset() == 0);
            c.check("SCENE-preview", REFS, seated && night && day && back && rode >= 22_000 && rode <= 25_000 && clean && trips(c, admin) == 0,
                    "앉음 " + seated + ", 낮에도 밤 하늘 " + night + "/마친 뒤 원래 시각 " + day + ", 원래 자리 " + back + " " + rode + "ms, 남은 엔티티 없음 " + clean + ", 이용 기록 " + trips(c, admin));
        });
    }

    private static Bot caller(Ctx c, String name, Location stand) {
        var bot = c.join(name);
        c.setBalance(bot, 100_000);
        stand(c, bot, stand);
        return bot;
    }

    private static int displays(Ctx c, Location base) {
        return c.main(() -> base.getWorld().getNearbyEntitiesByType(ItemDisplay.class, base, 8).size());
    }
}
