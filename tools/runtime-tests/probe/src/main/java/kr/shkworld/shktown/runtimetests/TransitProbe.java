package kr.shkworld.shktown.runtimetests;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.event.player.PlayerToggleSneakEvent;

/** 교통 단계(bus, taxi-train, taxi-map)가 함께 쓰는 지점 등록, 이동, 이용 기록 확인. */
final class TransitProbe {
    private TransitProbe() {
    }

    static Path data() {
        return Bukkit.getPluginManager().getPlugin("SHKTown").getDataFolder().toPath();
    }

    static String bundled(String name) throws IOException {
        try (var in = Bukkit.getPluginManager().getPlugin("SHKTown").getResource(name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    // --- 지점과 설정 ---

    static Location ground(Ctx c, World world, double x, double z) {
        return c.main(() -> new Location(world, x, world.getHighestBlockYAt((int) Math.floor(x), (int) Math.floor(z)) + 1, z));
    }

    /** 개발자처럼 그 자리에 서서 지점을 등록한다. */
    static List<String> register(Ctx c, Bot admin, String id, Location at) {
        c.run(() -> admin.player().teleport(at));
        c.ticks(5);
        var lines = c.commandAny(admin, "shkmap set " + id + " " + Ctx.ADMIN_REASON, 5_000, id);
        c.ticks(20);
        return lines;
    }

    /** 서 있는 자리 아래의 블록을 바라보고 등록한다. */
    static List<String> registerBlock(Ctx c, Bot admin, String id, Location at) {
        c.run(() -> admin.player().teleport(new Location(at.getWorld(), at.getX(), at.getY(), at.getZ(), 0, 90)));
        c.ticks(5);
        var lines = c.commandAny(admin, "shkmap setblock " + id + " " + Ctx.ADMIN_REASON, 5_000, id);
        c.ticks(20);
        return lines;
    }

    static List<String> registerZone(Ctx c, Bot admin, String id, String kind, Location from, Location to) {
        stand(c, admin, from);
        c.commandAny(admin, "shkmap pos1", 5_000, "1");
        stand(c, admin, to);
        c.commandAny(admin, "shkmap pos2", 5_000, "2");
        var lines = c.commandAny(admin, "shkmap setzone " + id + " " + kind + " " + Ctx.ADMIN_REASON, 5_000, id);
        c.ticks(20);
        return lines;
    }

    static void useBlock(Ctx c, Bot bot, Location above) {
        c.ticks(15); // 앞선 우클릭과 이어진 것으로 걸러지지 않게 사람처럼 잠시 뒤에 누른다
        c.run(() -> bot.useOn(above.getBlock().getRelative(0, -1, 0)));
    }

    static void reload(Ctx c) {
        c.console("shktown reload transit " + Ctx.ADMIN_REASON);
        c.ticks(20);
    }

    /** 현장에서 고치듯 transit.yml의 값을 바꾸고 다시 읽는다. */
    static void edit(Ctx c, String from, String to) throws IOException {
        var file = data().resolve("transit.yml");
        var text = Files.readString(file);
        if (!text.contains(from)) {
            throw new IllegalStateException("transit.yml에 없는 값: " + from);
        }
        Files.writeString(file, text.replace(from, to));
        reload(c);
    }

    /** 지점의 기둥을 채우거나 비운다. 안전한 자리는 같은 기둥에서만 찾는다 (SafeSpots). */
    static void fill(Ctx c, Location at, Material material) {
        c.run(() -> {
            for (int dy = 0; dy <= 4; dy++) {
                at.clone().add(0, dy, 0).getBlock().setType(material, false);
            }
        });
    }

    // --- 플레이어 ---

    static void stand(Ctx c, Bot bot, Location at) {
        c.run(() -> bot.player().teleport(at));
        c.ticks(5);
    }

    static boolean near(Bot bot, Location at) {
        var here = bot.player().getLocation();
        return here.getWorld().equals(at.getWorld()) && here.distanceSquared(at) <= 9;
    }

    static void sneak(Ctx c, Bot bot) {
        c.run(() -> Bukkit.getPluginManager().callEvent(new PlayerToggleSneakEvent(bot.player(), true)));
    }

    // --- 이용 기록 ---

    /** 가장 최근 이용: "종류 상태 요금 환불 국고". */
    static String trip(Ctx c, Bot bot) {
        try (var connection = c.core()) {
            return String.valueOf(Ctx.text(connection, "SELECT CONCAT_WS(' ', kind, state, fare, refunded, treasury) FROM transit_trips"
                    + " WHERE player_uuid = ? ORDER BY requested_at DESC, trip_id LIMIT 1", bot.id.toString()));
        } catch (SQLException e) {
            return "조회 실패 " + e;
        }
    }

    static long trips(Ctx c, Bot bot) {
        return c.coreScalar("SELECT COUNT(*) FROM transit_trips WHERE player_uuid = ? AND state <> 'REFUSED'", bot.id.toString());
    }

    /** 최근 이용의 요금 중 국고 원장에 실제로 들어간 돈. */
    static long treasury(Ctx c, Bot bot) {
        return c.coreScalar("SELECT COALESCE(SUM(e.delta), 0) FROM treasury_entries e WHERE e.ref_key LIKE CONCAT('%', (SELECT trip_id"
                + " FROM transit_trips WHERE player_uuid = ? ORDER BY requested_at DESC, trip_id LIMIT 1), '%')", bot.id.toString());
    }

    /** 최근 이용이 이렇게 끝나고 잔액이 {@code paid}만큼 줄었는지. 기록은 뒤에서 쓰므로 잠시 기다린다. */
    static boolean ended(Ctx c, Bot bot, String expected, double before, long paid) {
        for (int i = 0; i < 25 && !(trip(c, bot).equals(expected) && before - c.balance(bot) == paid); i++) {
            c.ticks(5);
        }
        return trip(c, bot).equals(expected) && before - c.balance(bot) == paid;
    }

    static String detail(Ctx c, Bot bot, double before) {
        return "기록 [" + trip(c, bot) + "], 낸 돈 " + (before - c.balance(bot));
    }
}
