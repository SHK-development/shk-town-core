package kr.shkworld.shktown.runtimetests;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Entity;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.util.Vector;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static kr.shkworld.shktown.runtimetests.Phases.T;

/** 실제 GSit와 Citizens가 있을 때 사람과 NPC를 우클릭한 결과. {@code clicks} 단계에서만 두 플러그인을 넣는다. */
final class ClickPhases {
    private static final String CLICKED = "npc-clicked";

    private ClickPhases() {
    }

    static String run(Ctx c) {
        var at = c.main(() -> {
            var floor = new Location(Bukkit.getWorlds().getFirst(), 700.5, 100, 700.5);
            for (int x = -2; x <= 2; x++) {
                for (int z = -2; z <= 6; z++) {
                    floor.clone().add(x, -1, z).getBlock().setType(Material.STONE);
                }
            }
            return floor;
        });
        var p = c.join("click_a");
        var other = c.join("click_b");
        stand(c, p, at, 0);
        stand(c, other, at.clone().add(0, 0, 2), 180);
        c.sleep(3_200); // 접속 직후 무적과 휴대폰 지급
        c.scenario("CLICK-ride", "프리알파 재검증 18", () -> ride(c, p, other));
        c.scenario("CLICK-npc", "프리알파 재검증 26·51", () -> npc(c, p, at.clone().add(0, 0, 4)));
        return "stop";
    }

    /** 25565의 GSit 설정에서는 빈손으로 사람을 우클릭해도 올라타지 않는다. 켜면 올라타는 것(대조)으로 클릭이 GSit에 닿는지 본다. */
    private static void ride(Ctx c, Bot p, Bot other) throws Exception {
        c.run(() -> p.player().getInventory().setItemInMainHand(null));
        click(c, p, other.player());
        c.ticks(20);
        boolean off = riding(c, p);
        var file = Bukkit.getPluginManager().getPlugin("GSit").getDataFolder().toPath().resolve("config.yml");
        var text = Files.readString(file, StandardCharsets.UTF_8);
        Files.writeString(file, text.replace("allow-sit: false", "allow-sit: true"), StandardCharsets.UTF_8);
        c.console("gsitreload");
        c.ticks(20);
        click(c, p, other.player());
        boolean on = c.await(() -> p.player().isInsideVehicle(), 3_000);
        c.run(() -> p.player().leaveVehicle());
        Files.writeString(file, text, StandardCharsets.UTF_8);
        c.console("gsitreload");
        c.ticks(20);
        c.check("CLICK-ride", "사람을 우클릭해도 올라타지 않는다", !off && on, "지금 설정에서 올라탐=" + off + " 켜면 올라탐(대조)=" + on);
    }

    /** 같은 NPC를 0.5초 간격으로 네 번 누르면 네 번 다 실행되고 기다리라는 영어 안내가 없다. 누르고 있을 때의 반복은 한 번이다. */
    private static void npc(Ctx c, Bot p, Location at) {
        c.console("npc create click_npc --at " + at.getX() + "," + at.getY() + "," + at.getZ() + "," + at.getWorld().getName());
        c.await(() -> found(at) != null, T);
        c.console("npc select 0");
        c.console("npc command add tellraw <p> \"" + CLICKED + "\"");
        c.ticks(20);
        var npc = c.main(() -> found(at));
        c.run(p::take);
        for (int i = 0; i < 4; i++) {
            click(c, p, npc);
            c.ticks(10);
        }
        var slow = c.main(p::take);
        c.ticks(20);
        for (int i = 0; i < 3; i++) {
            click(c, p, npc);
            c.ticks(3);
        }
        c.ticks(10);
        var held = c.main(p::take);
        c.check("CLICK-npc", "NPC를 빠르게 눌러도 모두 실행되고 영어 안내가 없다", count(slow) == 4 && count(held) == 1
                        && all(slow, held).stream().noneMatch(line -> line.toLowerCase().contains("wait") || line.contains("second")),
                "0.5초 간격 네 번=" + slow + " 누르고 있을 때=" + held);
    }

    private static List<String> all(List<String> first, List<String> second) {
        var all = new ArrayList<>(first);
        all.addAll(second);
        return all;
    }

    private static long count(List<String> lines) {
        return lines.stream().filter(line -> line.contains(CLICKED)).count();
    }

    private static Entity found(Location at) {
        return at.getNearbyEntities(1, 2, 1).stream().filter(entity -> entity.hasMetadata("NPC")).findFirst().orElse(null);
    }

    private static boolean riding(Ctx c, Bot p) {
        return c.main(() -> p.player().isInsideVehicle());
    }

    private static void click(Ctx c, Bot p, Entity target) {
        c.run(() -> {
            // 실제 클릭처럼 닿은 자리 이벤트가 먼저 온다. GSit는 이것만 본다
            var at = new PlayerInteractAtEntityEvent(p.player(), target, new Vector(0, 1, 0), EquipmentSlot.HAND);
            Bukkit.getPluginManager().callEvent(at);
            Bukkit.getPluginManager().callEvent(new PlayerInteractEntityEvent(p.player(), target, EquipmentSlot.HAND));
        });
    }

    private static void stand(Ctx c, Bot bot, Location at, float yaw) {
        c.run(() -> {
            bot.player().setGameMode(GameMode.SURVIVAL);
            var to = at.clone();
            to.setYaw(yaw);
            bot.player().teleport(to);
            bot.acknowledgeTeleport();
        });
    }
}
