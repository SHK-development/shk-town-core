package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.Phases.T;

import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Difficulty;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.inventory.EquipmentSlot;

/**
 * 능력치(배고픔·목마름, POLICIES-POL-089, QA T-CORE-024 V1~V4).
 *
 * <ul>
 *   <li>{@code vitals}: 0일 때 효과·작업 거부·섭취 회복(V2), 리스폰 재적용(V3), 재접속 저장(V1 a·b), 로드 실패(V4), 종료 전 값(V1 c).</li>
 *   <li>{@code after-vitals}: 재기동 뒤 DB 값과 접속 값(V1 c).</li>
 * </ul>
 * 한계: 섭취는 {@link PlayerItemConsumeEvent}를 직접 부른다(실제 먹기 동작 아님). 작업 거부는 Core의 작업 신호를 직접 보내 판정만 본다
 * (노드·낚시 리스너 연결은 코드 검토). 실제 감속·달리기 체감과 허기 줄 숨김은 클라이언트 검증(L4·L5)이다.
 */
final class VitalsPhases {
    static final String REFS = "vitals.md (POL-089)";
    private static final String BOT = "vbot";
    private static final String ADMIN = "shktown.vitals.admin";
    private static final NamespacedKey SLOW = new NamespacedKey("shktown", "vitals_empty");

    private VitalsPhases() {}

    static String run(Ctx c) {
        if (c.phase.equals("after-vitals")) {
            after(c);
        } else {
            vitals(c);
        }
        return "stop";
    }

    private static Player online(UUID id) {
        return Bukkit.getPlayer(id);
    }

    /** {@code 음식 수치 / 감속 여부}. */
    private static String body(Ctx c, UUID id) {
        return c.main(() -> {
            var player = online(id);
            if (player == null) {
                return "offline";
            }
            var speed = player.getAttribute(Attribute.MOVEMENT_SPEED);
            return player.getFoodLevel() + " " + (speed != null && speed.getModifier(SLOW) != null ? "slow" : "normal");
        });
    }

    /** 3초 동안 플레이어를 매 틱 돌리며 본 허기 가운데 가장 높은 값. 평화로움의 허기 증가와 먹기는 이 틱에서 일어난다. */
    private static int highestFood(Ctx c, Bot p) {
        int highest = 0;
        for (int i = 0; i < 60; i++) {
            c.ticks(1);
            highest = Math.max(highest, c.main(() -> {
                p.tick();
                return online(p.id).getFoodLevel();
            }));
        }
        return highest;
    }

    /** {@code /shkvitals get}의 hunger 부분 (예: "hunger 37/100 (normal)"). */
    private static String hunger(Ctx c, Bot bot) {
        var lines = c.command(bot, "shkvitals get " + BOT, "능력치", T);
        for (var line : lines) {
            int at = line.indexOf("hunger ");
            if (at >= 0) {
                int end = line.indexOf(')', at);
                return end < 0 ? line.substring(at) : line.substring(at, end + 1);
            }
        }
        return String.join(" | ", lines);
    }

    /** 능력치를 읽을 때까지 값을 정해 본다 (읽기 전에는 "읽지 못했거나"로 거부된다). */
    private static boolean set(Ctx c, Bot bot, String target, double value) {
        return c.await(() -> {
            var lines = c.command(bot, "shkvitals set " + target + " hunger " + value, "hunger", 3_000);
            return Ctx.has(lines, "정했습니다");
        }, T);
    }

    /** Core의 작업 시작 신호를 보낸다 (취소되지 않으면 true). */
    private static boolean workStart(Ctx c, UUID id, String work) {
        return c.main(() -> {
            var core = Bukkit.getPluginManager().getPlugin("SHKTown");
            var loader = core.getClass().getClassLoader();
            var event = Class.forName("kr.shkworld.shktown.listener.living.LivingWorkEvent", true, loader);
            @SuppressWarnings({"unchecked", "rawtypes"})
            Object kind = Enum.valueOf((Class) Class.forName("kr.shkworld.shktown.core.vitals.Work", true, loader), work);
            return (Boolean) event.getMethod("start", Player.class, kind.getClass(), String.class).invoke(null, online(id), kind, "");
        });
    }

    private static void eat(Ctx c, UUID id, String item) {
        c.run(() -> {
            var player = online(id);
            Bukkit.getPluginManager().callEvent(new PlayerItemConsumeEvent(player, Ctx.item(item, 1), EquipmentSlot.HAND));
        });
    }

    private static void dieAndRespawn(Ctx c, UUID id) {
        c.run(() -> online(id).setHealth(0));
        c.await(() -> online(id) != null && online(id).isDead(), T);
        c.run(() -> online(id).spigot().respawn());
        c.await(() -> online(id) != null && !online(id).isDead(), T);
        c.ticks(5); // 리스폰 다음 틱에 다시 건다
    }

    /**
     * 능력치 상태에 맞춰 고정되는 허기와 이동. 평화로움에서는 허기가 저절로 1씩 오르므로 제품이 1 낮게 둔다
     * (VitalsService.foodLevel: 20이면 음식을 먹을 수 없고, 7이면 달릴 수 있다).
     */
    private static String body(Ctx c, UUID id, int food) {
        boolean peaceful = c.main(() -> online(id).getWorld().getDifficulty()) == Difficulty.PEACEFUL;
        return (peaceful ? food - 1 : food) + " normal";
    }

    /** 정한 값에서 접속 중 시간 감소(0.5/분)만큼 줄었을 수 있다: 정한 값 이하, 1 미만 차이. */
    private static boolean near(double stored, double set) {
        return stored <= set && stored > set - 1;
    }

    private static double stored(Ctx c, UUID id) {
        return c.coreScalarDouble("SELECT amount FROM player_vitals WHERE player_uuid = ? AND vital = 'hunger'", id.toString());
    }

    private static void vitals(Ctx c) {
        var p = c.join(BOT, ADMIN);
        var id = p.id;

        c.scenario("VT-empty", REFS, () -> {
            boolean loaded = set(c, p, BOT, 0);
            var empty = body(c, id);
            boolean nodeBlocked = !workStart(c, id, "MINING");
            boolean fishBlocked = !workStart(c, id, "FISHING");
            eat(c, id, "shktown:facility_hardtack");
            c.ticks(2);
            var ate = body(c, id);
            var value = hunger(c, p);
            c.check("VT-empty", "0이면 허기 6(평화로움 5, 달리기 불가)이고 생활 작업은 된다, 건빵으로 회복하면 풀림 (V2)",
                    loaded && empty.equals(body(c, id, 6)) && !nodeBlocked && !fishBlocked && ate.equals(body(c, id, 19))
                            && value.equals("hunger 5/100 (low)"), // 건빵 5(POL-109)는 낮음 기준(20) 이하
                    "읽음=" + loaded + " 0일때=[" + empty + "] 노드거부=" + nodeBlocked + " 낚시거부=" + fishBlocked
                            + " 먹은뒤=[" + ate + "] 값=[" + value + "]");
            c.check("VT-work-ok", "0이 아니면 작업 시작 가능", workStart(c, id, "MINING"), "");
        });

        c.scenario("VT-peaceful", REFS, () -> {
            var before = c.main(() -> online(id).getWorld().getDifficulty());
            c.run(() -> online(id).getWorld().setDifficulty(Difficulty.PEACEFUL));
            try {
                set(c, p, BOT, 0);
                int blocked = highestFood(c, p);
                set(c, p, BOT, 50);
                int normal = highestFood(c, p);
                c.run(() -> {
                    online(id).getInventory().setItemInMainHand(Ctx.item("shktown:facility_hardtack", 2));
                    p.tick();
                    p.useMainHand();
                });
                highestFood(c, p); // 3초 동안 먹는다 (1.6초 걸린다)
                boolean eaten = c.main(() -> online(id).getInventory().getItemInMainHand().getAmount()) == 1;
                var value = hunger(c, p);
                c.check("VT-peaceful", "평화로움에서 허기가 올라도 0이면 6까지, 평소 20 미만이고 건빵이 실제로 먹힌다",
                        blocked == 6 && normal > 6 && normal < 20 && eaten && value.startsWith("hunger 55/"),
                        "0일때 최고=" + blocked + " 평소 최고=" + normal + " 먹음=" + eaten + " 값=[" + value + "]");
            } finally {
                c.run(() -> {
                    online(id).getInventory().setItemInMainHand(null);
                    online(id).getWorld().setDifficulty(before);
                });
            }
        });

        c.scenario("VT-respawn", REFS, () -> {
            set(c, p, BOT, 0);
            dieAndRespawn(c, id);
            var emptyAfter = body(c, id);
            set(c, p, BOT, 50);
            dieAndRespawn(c, id);
            var normalAfter = body(c, id);
            c.check("VT-respawn", "리스폰해도 0이면 허기 6, 정상이면 허기 19, 평화로움은 1씩 낮다 (V3)",
                    emptyAfter.equals(body(c, id, 6)) && normalAfter.equals(body(c, id, 19)),
                    "0 리스폰=[" + emptyAfter + "] 50 리스폰=[" + normalAfter + "]");
        });

        c.scenario("VT-rejoin", REFS, () -> {
            set(c, p, BOT, 37);
            c.run(p::quit);
            boolean saved = c.await(() -> near(stored(c, id), 37), T);
            var back = c.join(BOT, ADMIN);
            set(c, back, BOT, 41); // 다시 읽을 때까지 기다린다 (읽기 전에는 거부)
            var first = hunger(c, back);
            c.run(back::quit);
            var again = c.join(BOT, ADMIN); // 저장이 끝나기 전에 다시 접속: 들고 있던 값을 쓴다
            boolean held = c.await(() -> hunger(c, again).equals("hunger 41/100 (normal)"), T);
            boolean savedAgain = c.await(() -> near(stored(c, id), 41), T);
            c.check("VT-rejoin", "접속 종료 저장 뒤 재접속, 저장 중 재접속 모두 같은 값 (V1 a·b)",
                    saved && first.equals("hunger 41/100 (normal)") && held && savedAgain,
                    "37저장=" + saved + " 재접속후41=[" + first + "] 바로재접속=" + held + " 41저장=" + savedAgain);
        });

        c.scenario("VT-loadfail", REFS, () -> {
            var other = "vbot_nodb";
            c.docker("stop", "core.container");
            var q = c.join(other, ADMIN);
            boolean logged = c.await(() -> c.serverLog().contains("능력치를 읽지 못해 이번 접속 동안 능력치를 적용하지 않습니다"), T);
            var refused = c.command(q, "shkvitals set " + other + " hunger 5", "hunger", 3_000);
            var food = body(c, q.id);
            var normal = body(c, q.id, 19);
            c.docker("start", "core.container");
            c.run(q::quit);
            c.sleep(3_000);
            long rows = c.coreScalar("SELECT COUNT(*) FROM player_vitals WHERE player_uuid = ?", q.id.toString());
            c.check("VT-loadfail", "읽기 실패: SEVERE, 적용 안 함(허기 19 또는 평화로움 18, 설정 거부), 최대치로 저장 안 함 (V4)",
                    logged && Ctx.has(refused, "읽지 못했거나") && food.equals(normal) && rows == 0,
                    "로그=" + logged + " 설정=" + refused + " 몸=[" + food + "] 행=" + rows);
        });

        // V1 c: 이 값을 들고 서버를 끈다. after-vitals가 재기동 뒤 확인한다
        c.scenario("VT-shutdown-set", REFS, () -> {
            // 같은 이름(같은 UUID)의 Bot이 접속마다 새로 생기므로 마지막에 접속한 것을 쓴다 (앞의 것은 끊긴 연결)
            var bots = c.bots().stream().filter(b -> b.name.equals(BOT)).toList();
            var bot = bots.isEmpty() || !bots.getLast().online() ? c.join(BOT, ADMIN) : bots.getLast();
            boolean ok = set(c, bot, BOT, 43);
            var value = hunger(c, bot);
            c.check("VT-shutdown-set", "종료 직전 값 43", ok && value.equals("hunger 43/100 (normal)"), "값=[" + value + "]");
        });
    }

    private static void after(Ctx c) {
        c.scenario("VT-restart", REFS, () -> {
            var p = c.join(BOT, ADMIN);
            double row = stored(c, p.id);
            boolean back = c.await(() -> hunger(c, p).equals("hunger 43/100 (normal)"), T);
            c.check("VT-restart", "서버 종료 때 저장한 값이 재기동 뒤 DB와 접속 값에 같음 (V1 c)", near(row, 43) && back,
                    "DB=" + row + " 접속값=[" + hunger(c, p) + "]");
        });
    }
}
