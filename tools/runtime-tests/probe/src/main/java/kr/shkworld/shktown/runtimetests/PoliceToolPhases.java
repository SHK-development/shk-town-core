package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.Phases.T;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;

/**
 * 전기충격기, 테이저건, 수갑 (civil-service.md CIVIL-REQ-031·032). 공중에 만든 바닥에서 근무 중인 경찰이 시민을 쏘고 체포한다.
 * 쏘는 것은 사용 패킷으로, 수갑은 사람을 우클릭한 이벤트로 넣는다. 흉조는 절도를 하지 않고 플러그인 안의 값을 직접 넣는다.
 */
final class PoliceToolPhases {
    private static final String REFS = "civil-service.md CIVIL-REQ-031·032";
    private static final String STUN_GUN = "shktown:police_stun_gun";
    private static final String TASER = "shktown:police_taser";
    private static final String CARTRIDGE = "shktown:police_taser_cartridge";
    private static final String CUFFS = "shktown:police_handcuff";
    private static final String HELPLESS = "전당포를 이용할 수 없습니다";
    private static final String STOLEN = "shktown:theft_vinyl_bag";
    /** 퇴근할 때 사라져야 하는 도구 전부. */
    static final List<String> TOOLS = List.of(CUFFS, STUN_GUN, TASER, CARTRIDGE, "shktown:police_baton", "shktown:police_pistol",
            "shktown:police_pistol_ammo", "shktown:police_heavy_pistol", "shktown:police_heavy_pistol_ammo");
    private static final long COOLDOWN = 5_200;

    private static Location floor;

    private PoliceToolPhases() {}

    static void run(Ctx c, Bot officer, Location near) {
        floor = near.clone();
        floor.setY(200);
        c.run(() -> {
            for (int x = -2; x <= 2; x++) {
                for (int z = -2; z <= 22; z++) {
                    floor.clone().add(x, -1, z).getBlock().setType(Material.STONE);
                }
            }
        });
        var suspect = EquipmentPhases.join(c, "polsuspect");
        c.run(() -> suspect.player().setGameMode(org.bukkit.GameMode.SURVIVAL));
        c.sleep(3_200); // 접속 직후 무적
        stunGun(c, officer, suspect);
        taser(c, officer, suspect);
        cuffs(c, officer, suspect);
    }

    /** 바닥의 z 위치에 세운다. 경찰은 +z를, 시민은 경찰을 본다. */
    private static void stand(Ctx c, Bot bot, double z, float yaw) {
        c.run(() -> {
            var at = floor.clone().add(0, 0, z);
            at.setYaw(yaw);
            at.setPitch(0);
            bot.player().teleport(at);
            bot.acknowledgeTeleport();
        });
        c.ticks(3);
    }

    private static void hold(Ctx c, Bot bot, String item, int amount) {
        PolicePhases.emptyBag(c, bot);
        c.run(() -> {
            bot.player().getInventory().setHeldItemSlot(0);
            bot.player().getInventory().setItem(0, Ctx.item(item, amount));
        });
        c.ticks(3);
    }

    /** 우클릭을 짧게 한 번 하고 그동안 받은 안내를 돌려준다. */
    private static List<String> use(Ctx c, Bot bot) {
        c.run(bot::take);
        c.run(bot::startUsingMainHand);
        c.ticks(2);
        c.run(bot::stopUsing);
        c.ticks(12);
        return c.main(bot::take);
    }

    private static List<String> cuff(Ctx c, Bot officer, Bot target) {
        c.run(officer::take);
        c.run(() -> Bukkit.getPluginManager().callEvent(
                new PlayerInteractEntityEvent(officer.player(), target.player(), EquipmentSlot.HAND)));
        c.ticks(3);
        return c.main(officer::take);
    }

    /** 옆으로 걸어 본다. 움직였으면 참. */
    private static boolean walks(Ctx c, Bot bot) {
        double before = c.main(() -> bot.player().getLocation().getX());
        double step = before > floor.getX() ? -0.2 : 0.2;
        for (int i = 0; i < 3; i++) {
            c.run(() -> bot.sendMove(step, 0));
            c.ticks(1);
        }
        return Math.abs(c.main(() -> bot.player().getLocation().getX()) - before) > 0.1;
    }

    private static int used(Ctx c, Bot bot) {
        return c.main(() -> bot.player().getInventory().getItemInMainHand().getItemMeta() instanceof Damageable meta && meta.hasDamage()
                ? meta.getDamage() : 0);
    }

    private static void stunGun(Ctx c, Bot officer, Bot suspect) {
        c.scenario("POL-stun", REFS, () -> {
            hold(c, officer, STUN_GUN, 1);
            stand(c, officer, 0, 0);
            stand(c, suspect, 3.5, 180);
            var far = use(c, officer);
            c.check("POL-stun-range", REFS, Ctx.has(far, "빗나갔습니다") && walks(c, suspect) && used(c, officer) == 1,
                    "2블록보다 멀면 맞지 않고 사용 횟수는 준다: " + far + " 쓴 횟수=" + used(c, officer));
            var again = use(c, officer);
            c.sleep(1_000);
            var waiting = use(c, officer);
            c.check("POL-stun-cooldown", REFS, !Ctx.has(again, "빗나갔습니다") && Ctx.has(waiting, "초 뒤에 다시") && used(c, officer) == 1,
                    "재사용 대기 중에는 쏘지 못한다: " + again + " / " + waiting);

            c.sleep(COOLDOWN);
            stand(c, suspect, 2.2, 180);
            c.run(() -> List.of(0, 1).forEach(y -> floor.clone().add(0, y, 1).getBlock().setType(Material.GLASS)));
            var wall = use(c, officer);
            boolean blocked = Ctx.has(wall, "빗나갔습니다") && walks(c, suspect);
            c.run(() -> List.of(0, 1).forEach(y -> floor.clone().add(0, y, 1).getBlock().setType(Material.AIR)));
            c.check("POL-stun-wall", REFS, blocked, "벽 너머는 맞지 않는다: " + wall);

            c.sleep(COOLDOWN);
            stand(c, suspect, 1.6, 180);
            double health = c.main(() -> suspect.player().getHealth());
            c.run(suspect::take);
            var hit = use(c, officer);
            boolean stuck = !walks(c, suspect);
            boolean told = c.main(() -> suspect.saw("움직일 수 없습니다"));
            boolean same = c.main(() -> suspect.player().getHealth()) == health;
            c.sleep(2_200);
            c.check("POL-stun-hit", REFS, Ctx.has(hit, "맞혔습니다") && stuck && told && same && walks(c, suspect),
                    "맞으면 피해 없이 2초 동안 움직이지 못한다: " + hit + " 멈춤=" + stuck + " 안내=" + told + " 체력 그대로=" + same);

            hold(c, suspect, STUN_GUN, 1);
            var citizen = use(c, suspect);
            c.check("POL-stun-citizen", REFS, Ctx.has(citizen, "근무 중인 경찰만") && used(c, suspect) == 0, "시민은 쓰지 못한다: " + citizen);
            PolicePhases.emptyBag(c, suspect);

            c.sleep(COOLDOWN);
            c.run(() -> officer.player().getInventory().getItemInMainHand().editMeta(Damageable.class, meta -> meta.setDamage(9)));
            var last = use(c, officer);
            c.check("POL-stun-spent", REFS, c.count(officer, STUN_GUN) == 0 && Ctx.has(last, "다 썼습니다"), "열 번째에 사라진다: " + last);
        });
    }

    private static void taser(Ctx c, Bot officer, Bot suspect) {
        c.scenario("POL-taser", REFS, () -> {
            c.sleep(COOLDOWN);
            hold(c, officer, TASER, 1);
            stand(c, officer, 0, 0);
            stand(c, suspect, 10, 180);
            var empty = use(c, officer);
            c.check("POL-taser-empty", REFS, Ctx.has(empty, "카트리지가 없습니다") && walks(c, suspect), "카트리지 없이는 쏘지 못한다: " + empty);

            c.run(() -> officer.player().getInventory().setItem(5, Ctx.item(CARTRIDGE, 3)));
            stand(c, suspect, 10, 180);
            double health = c.main(() -> suspect.player().getHealth());
            var hit = use(c, officer);
            boolean stuck = !walks(c, suspect);
            c.check("POL-taser-hit", REFS, Ctx.has(hit, "맞혔습니다") && stuck && c.count(officer, CARTRIDGE) == 2
                    && c.main(() -> suspect.player().getHealth()) == health, "10블록에서 맞고 카트리지 1개만 준다: " + hit + " 멈춤=" + stuck
                    + " 남은 카트리지=" + c.count(officer, CARTRIDGE));

            c.sleep(COOLDOWN);
            stand(c, suspect, 18, 180);
            var far = use(c, officer);
            boolean gone = c.await(() -> floor.getWorld().getNearbyEntities(floor, 30, 10, 30,
                    entity -> entity instanceof org.bukkit.entity.Snowball).isEmpty(), T);
            c.check("POL-taser-range", REFS, Ctx.has(far, "빗나갔습니다") && walks(c, suspect) && gone && c.count(officer, CARTRIDGE) == 1,
                    "15블록보다 멀면 맞지 않고 투사체가 사라진다: " + far + " 사라짐=" + gone);

            c.sleep(COOLDOWN);
            stand(c, suspect, 5, 180);
            c.run(() -> officer.player().hidePlayer(Bukkit.getPluginManager().getPlugin("SHKTown"), suspect.player()));
            c.run(officer::take);
            c.run(officer::startUsingMainHand);
            boolean passed = c.await(() -> floor.getWorld().getNearbyEntities(floor, 30, 10, 30,
                    entity -> entity instanceof org.bukkit.entity.Snowball && entity.getLocation().distance(floor) > 7).size() == 1, T);
            c.run(officer::stopUsing);
            boolean free = walks(c, suspect);
            c.run(() -> officer.player().showPlayer(Bukkit.getPluginManager().getPlugin("SHKTown"), suspect.player()));
            c.check("POL-taser-hidden", REFS, passed && free, "숨은 운영진에게는 맞지 않고 그대로 지나간다: 지나감=" + passed + " 움직임=" + free);
        });
    }

    private static List<String> pawn(Ctx c, Bot bot) {
        c.run(() -> {
            bot.take();
            bot.player().performCommand("전당포 개봉 " + STOLEN);
        });
        c.ticks(3);
        return c.main(bot::take);
    }

    private static void cuffs(Ctx c, Bot officer, Bot suspect) {
        c.scenario("POL-cuff", REFS, () -> {
            stand(c, officer, 0, 0);
            stand(c, suspect, 1.6, 180);
            allowDrops(c, suspect);
            c.run(() -> {
                suspect.player().getInventory().setItem(4, Ctx.item(STOLEN, 3));
                suspect.player().getInventory().setItem(5, new ItemStack(Material.BREAD, 2));
            });
            omen(c, suspect);
            hold(c, officer, CUFFS, 2);
            var free = cuff(c, officer, suspect);
            c.check("POL-cuff-free", REFS, Ctx.has(free, "무방비이거나 기절한") && c.count(officer, CUFFS) == 2, "움직일 수 있으면 채우지 못한다: " + free);

            omens(c).remove(suspect.id);
            stun(c, suspect);
            var innocent = cuff(c, officer, suspect);
            c.check("POL-cuff-innocent", REFS, Ctx.has(innocent, "흉조가 걸려 있지 않아") && c.count(officer, CUFFS) == 2
                    && c.count(suspect, STOLEN) == 3, "흉조가 없으면 체포하지 못하고 수갑이 남는다: " + innocent);

            c.sleep(2_200);
            var pawnFree = pawn(c, suspect);
            stun(c, suspect);
            boolean stunned = heldStill(c, suspect);
            StackPhases.staysInBag(c, suspect, "POL-spill-helpless", STOLEN);
            var pawnStunned = pawn(c, suspect);
            c.sleep(2_200);
            boolean freed = c.main(() -> dropRefused(suspect, 5)) == Boolean.FALSE;
            c.run(() -> suspect.player().closeInventory());
            omen(c, suspect);
            stun(c, suspect);
            c.run(suspect::take);
            var arrested = cuff(c, officer, suspect);
            boolean told = c.main(() -> suspect.saw("체포되었습니다"));
            c.sleep(2_500); // 무방비 2초가 지나도 묶여 있다
            boolean stuck = !walks(c, suspect);
            boolean bound = heldStill(c, suspect);
            c.check("POL-cuff-hold", REFS, stunned && freed && bound, "무방비이거나 체포된 동안 버리기, 창 열기, 클릭을 막고 풀리면 버릴 수 있다: 무방비="
                    + stunned + " 풀린 뒤=" + freed + " 체포=" + bound);
            var states = blockedStates(c, suspect);
            c.check("POL-cuff-arrest", REFS, Ctx.has(arrested, "체포했습니다") && told && stuck && c.count(officer, CUFFS) == 1
                    && !omens(c).containsKey(suspect.id) && c.count(suspect, STOLEN) == 0 && states.contains("RESTRAINED")
                    && c.main(() -> suspect.player().getInventory().contains(Material.BREAD, 2)),
                    "체포하면 수갑 1개, 흉조와 도난품이 없어지고 교통도 못 쓴다: " + arrested + " 안내=" + told + " 멈춤=" + stuck + " 상태=" + states);
            omen(c, suspect);
            var twice = cuff(c, officer, suspect);
            c.check("POL-cuff-twice", REFS, Ctx.has(twice, "이미 체포") && c.count(officer, CUFFS) == 1, "두 번 채우지 않는다: " + twice);

            c.run(suspect::quit);
            c.sleep(1_000);
            var back = EquipmentPhases.join(c, "polsuspect");
            c.sleep(3_200);
            stand(c, back, 1.6, 180);
            c.check("POL-cuff-rejoin", REFS, walks(c, back), "다시 접속하면 묶여 있지 않다");

            omen(c, back);
            allowDrops(c, back);
            c.run(() -> {
                back.player().getInventory().setItem(4, Ctx.item(STOLEN, 3));
                back.player().getInventory().setItem(5, new ItemStack(Material.BREAD, 2));
                back.player().openInventory(Bukkit.createInventory(null, 27));
            });
            HealthPhases.set(c, back, "health", 5);
            HealthPhases.hit(c, back.id, 2, null);
            boolean fainted = c.await(() -> HealthPhases.ph(c, back.id, "health_fainted").equals("true"), T);
            boolean closed = c.main(() -> back.player().getOpenInventory().getTopInventory().getSize() != 27);
            StackPhases.staysInBag(c, back, "POL-spill-fainted", STOLEN);
            StackPhases.staysInBag(c, officer, "POL-spill-duty", TASER);
            StackPhases.quitHolding(c, "POL-quit-stolen", STOLEN, true);
            StackPhases.staysInBag(c, officer, "POL-spill-phone", "shktown:service_smartphone");
            boolean loot = c.main(() -> dropRefused(back, 4));
            boolean other = c.main(() -> !dropRefused(back, 5));
            // 상자 27칸 다음은 가방 9~35번 칸(27~53)과 핫바(54~)다
            c.run(() -> back.player().openInventory(Bukkit.createInventory(null, 27)));
            boolean moveLoot = EquipmentPhases.click(c, back, 58, ClickType.SHIFT_LEFT);
            boolean moveOther = EquipmentPhases.click(c, back, 59, ClickType.SHIFT_LEFT);
            c.run(() -> back.player().closeInventory());
            c.check("POL-faint-goods", REFS, fainted && closed && loot && other && moveLoot && !moveOther && c.count(back, STOLEN) == 3,
                    "기절하면 보관함이 닫히고 도난품만 버리거나 옮길 수 없다: 닫힘=" + closed + " 도난품 버리기 막힘=" + loot + " 빵 버림=" + other
                            + " 도난품 옮기기 막힘=" + moveLoot + " 빵 옮기기 막힘=" + moveOther);
            var pawnFainted = pawn(c, back);
            c.check("POL-pawn-helpless", REFS, !pawnFree.isEmpty() && !Ctx.has(pawnFree, HELPLESS) && Ctx.has(pawnStunned, HELPLESS)
                    && Ctx.has(pawnFainted, HELPLESS), "무방비이거나 기절한 동안에는 전당포 명령을 받지 않는다: 평소=" + pawnFree + " 무방비="
                    + pawnStunned + " 기절=" + pawnFainted);
            var down = cuff(c, officer, back);
            c.check("POL-cuff-fainted", REFS, fainted && Ctx.has(down, "체포했습니다") && c.count(officer, CUFFS) == 0 && c.count(back, STOLEN) == 0
                    && !omens(c).containsKey(back.id), "기절한 사람도 체포한다: 기절=" + fainted + " " + down);
            c.run(back::quit);
            c.sleep(1_000);
        });
    }

    private static Object core(String field) throws ReflectiveOperationException {
        var plugin = Bukkit.getPluginManager().getPlugin("SHKTown");
        return read(plugin, field);
    }

    private static Object read(Object owner, String name) throws ReflectiveOperationException {
        var field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    @SuppressWarnings("unchecked")
    private static Map<UUID, Object> omens(Ctx c) {
        return c.main(() -> (Map<UUID, Object>) read(core("vendingTheft"), "omens"));
    }

    private static void omen(Ctx c, Bot bot) {
        var map = omens(c);
        c.main(() -> {
            var type = Class.forName("kr.shkworld.shktown.core.theft.Omen", true,
                    Bukkit.getPluginManager().getPlugin("SHKTown").getClass().getClassLoader());
            var omen = type.getDeclaredConstructor().newInstance();
            type.getMethod("apply", long.class, long.class).invoke(omen, 600_000L, System.currentTimeMillis());
            return map.put(bot.id, omen);
        });
    }

    /** 버리기, 상자 열기, 소지품 창 클릭이 모두 막히고 도난품이 그대로인가. */
    private static boolean heldStill(Ctx c, Bot bot) {
        int before = c.count(bot, STOLEN);
        boolean refused = c.main(() -> (before == 0 || dropRefused(bot, 4)) && dropRefused(bot, 5) && bot.player().openInventory(Bukkit.createInventory(null, 27)) == null);
        return refused && EquipmentPhases.click(c, bot, 40, ClickType.LEFT) && c.count(bot, STOLEN) == before;
    }

    /** 이 서버는 버리기를 모두 막으므로, 묶였을 때 막는 것만 보려면 그 제한을 풀어 준다. */
    private static void allowDrops(Ctx c, Bot bot) {
        c.run(() -> bot.player().addAttachment(Bukkit.getPluginManager().getPlugin("SHKTown"), "shktown.item.bypass", true));
    }

    /** Q 키로 이 칸에서 한 개를 버려 본다. 버려지면 도로 넣는다. */
    private static boolean dropRefused(Bot bot, int slot) {
        var inventory = bot.player().getInventory();
        inventory.setHeldItemSlot(slot);
        var before = inventory.getItem(slot);
        if (before == null) {
            return false;
        }
        var kept = before.clone();
        bot.player().dropItem(false);
        var after = inventory.getItem(slot);
        inventory.setItem(slot, kept);
        inventory.setHeldItemSlot(0);
        return kept.equals(after);
    }

    /** 무방비로 만든다. 쏘는 경로는 앞에서 보았으므로 대기시간을 기다리지 않는다. */
    private static void stun(Ctx c, Bot bot) {
        long now = System.currentTimeMillis();
        c.main(() -> {
            var restraints = core("restraints");
            restraints.getClass().getMethod("stun", UUID.class, long.class, long.class).invoke(restraints, bot.id, now + 2_000, now);
            return null;
        });
    }

    private static String blockedStates(Ctx c, Bot bot) {
        return c.main(() -> {
            var plugin = Bukkit.getPluginManager().getPlugin("SHKTown");
            var method = plugin.getClass().getDeclaredMethod("transitBlockedStates", org.bukkit.entity.Player.class);
            method.setAccessible(true);
            return method.invoke(plugin, bot.player()).toString();
        });
    }
}
