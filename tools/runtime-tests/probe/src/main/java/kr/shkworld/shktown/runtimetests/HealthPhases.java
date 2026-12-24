package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.Phases.T;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import me.clip.placeholderapi.PlaceholderAPI;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.attribute.Attribute;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityRegainHealthEvent;
import org.bukkit.event.entity.EntityRegainHealthEvent.RegainReason;
import org.bukkit.event.entity.PlayerDeathEvent;

/**
 * 공통 체력 (POL-048 서버 전체 적용, T-CORE-030, QA T-QA-019 VH-*). PlaceholderAPI를 넣은 {@code health} 단계.
 *
 * <ul>
 *   <li>VH-damage: 일반·낙하·몹 피해가 배율(5)만큼 가상 체력에서 깎이고, 바닐라 체력은 가득, %shktown_health_current%가 같다.</li>
 *   <li>VH-nodeath: 0HP가 되어도 실제 사망 없이 기절(기절 체력 20). 기절 중 채팅·이동·공격·생활 작업이 막힌다.
 *       기절 체력이 0이 되면 실제 사망 없이 부활 체력 30.</li>
 *   <li>VH-regen: 배고픔 79면 회복 없음, 90이면 회복하다 30에서 멈춤, 바닐라 회복(SATIATED·REGEN) 취소.</li>
 * </ul>
 * 한계: 피해는 {@code Player#damage}로 낸다(실제 낙하·몹 AI 아님). 기절 제한시간 만료(5분)는 단위 테스트(HealthRulesTest)로 본다.
 * 피격 효과·이동 제한 체감은 클라이언트 검증(L4·L5)이다.
 */
final class HealthPhases {
    static final String REFS = "vitals.md 6장 (POL-048, T-CORE-030)";
    private static final String BOT = "hbot";
    static final String ADMIN = "shktown.vitals.admin";

    private HealthPhases() {}

    private static final String STOP_BOT = "hstop";
    /** 서버 정지 전 기절 상태: 자리(스폰 +20,+20), 기절 체력 15(20에서 피해 1 × 배율 5), 잔액. */
    private static final double STOP_FAINT_HEALTH = 15;
    private static final double STOP_MONEY = 100_000;

    /**
     * 서버 정지 → 재접속 → 기절 재개 (PM 판단 2026-12-16, 결정 ③ 취지 해석). {@code health-stop}: 스폰에서 떨어진 곳에서 기절시키고
     * 기절 체력을 15로 깎은 뒤 정상 종료. {@code after-health-stop}: 재접속하면 같은 자리에서 기절 중, 기절 체력 15, 남은 시간은
     * 정지 전 값에서 꺼져 있던 시간을 빼지 않음(> 4분), 사망 페널티 없음(잔액 그대로).
     * 한계: 크래시(halt)는 서버 자동 저장 시점에 따라 남은 시간이 달라 같은 방식으로 판정하지 않는다(코드 검토).
     */
    static String stop(Ctx c) {
        if (c.phase.equals("health-stop")) {
            var p = c.join(STOP_BOT, ADMIN);
            var id = p.id;
            settle(c);
            c.scenario("VH-stop-faint", REFS + " 서버 정지 준비", () -> {
                c.run(() -> online(id).teleport(online(id).getWorld().getSpawnLocation().clone().add(20, 0, 20)));
                c.setBalance(p, STOP_MONEY);
                set(c, p, "health", 5);
                hit(c, id, 2, null);
                c.sleep(1_500);
                hit(c, id, 1, null); // 기절 중 피해 5 → 기절 체력 15
                var faintHealth = ph(c, id, "health_faint_current");
                c.check("VH-stop-faint", "정지 전 기절·기절 체력 15", ph(c, id, "health_fainted").equals("true")
                        && faintHealth.equals("15"), "기절체력=" + faintHealth + " 남은초=" + ph(c, id, "health_faint_seconds"));
            });
            return "stop";
        }
        var p = c.join(STOP_BOT, ADMIN);
        var id = p.id;
        c.scenario("VH-stop-resume", REFS + " 서버 정지 뒤 기절 이어가기", () -> {
            boolean resumed = c.await(() -> ph(c, id, "health_fainted").equals("true"), 5_000);
            var faintHealth = ph(c, id, "health_faint_current");
            var seconds = ph(c, id, "health_faint_seconds");
            double spot = c.main(() -> online(id).getLocation().distance(
                    online(id).getWorld().getSpawnLocation().clone().add(20, 0, 20)));
            c.sleep(2_000);
            double money = c.balance(p);
            c.check("VH-stop-resume", "재접속 때 같은 자리에서 기절 재개, 기절 체력 15, 남은 시간 유지(> 4분), 페널티 없음",
                    resumed && faintHealth.equals("15") && !seconds.isEmpty() && Integer.parseInt(seconds) > 240 && spot < 2
                            && Math.abs(money - STOP_MONEY) < 0.01,
                    "기절=" + resumed + " 기절체력=" + faintHealth + " 남은초=" + seconds + " 자리오차=" + spot + " 잔액=" + money);
        });
        return "stop";
    }

    /**
     * 접속 직후 바닐라 무적 시간(ServerPlayer.spawnInvulnerableTime 60틱 = 3초) 동안에는 피해 이벤트가 생기지 않는다.
     * 피해를 넣는 시나리오는 그 뒤에 시작한다 (2026-12-17 Core: 접속 1초 뒤 피해가 모두 무시돼 VH-damage 등이 FAIL).
     */
    static void settle(Ctx c) {
        c.sleep(3_500);
    }

    static String run(Ctx c) {
        var p = c.join(BOT, ADMIN);
        settle(c);
        var deaths = new AtomicInteger();
        var id = p.id;
        c.run(() -> Bukkit.getPluginManager().registerEvents(new Listener() {
            @EventHandler
            public void onDeath(PlayerDeathEvent event) {
                if (event.getPlayer().getUniqueId().equals(id)) {
                    deaths.incrementAndGet();
                }
            }
        }, c.plugin));
        damage(c, p);
        blood(c, p);
        noDeath(c, p, deaths);
        downed(c);
        regen(c, p);
        var patient = c.join("vh_bandage", ADMIN); // 붕대의 회복이 이어져 자연 회복을 재는 봇에게는 쓰지 않는다
        settle(c);
        bandage(c, patient);
        quitDeath(c, p);
        return "stop";
    }

    private static double balance(Ctx c, UUID id) {
        return c.main(() -> {
            var reg = Bukkit.getServicesManager().getRegistration(net.milkbowl.vault.economy.Economy.class);
            return reg == null ? -1 : reg.getProvider().getBalance(Bukkit.getOfflinePlayer(id));
        });
    }

    /**
     * 기절 중 접속 종료 = 즉시 사망 (개발자 결정 2026-12-16 ③④): 접속 종료 때 페널티(보유 돈 5% [임시]), 다음 접속 때 병원
     * (설정 없음 → 월드 스폰)에서 체력 100으로 부활. 한계: 서버가 갑자기 꺼진 경우(PDC 기절 표시)는 프로브로 재현하지 않는다.
     */
    private static void quitDeath(Ctx c, Bot p) {
        var id = p.id;
        c.scenario("VH-quit-death", REFS, () -> {
            c.run(() -> {
                var reg = Bukkit.getServicesManager().getRegistration(net.milkbowl.vault.economy.Economy.class);
                if (reg != null) {
                    reg.getProvider().depositPlayer(online(id), 100_000);
                }
            });
            c.command(p, "거래내역", "잔액", T); // 앞의 입금을 기타 입출금으로 먼저 정리한다
            c.sleep(1_500);
            double before = balance(c, id);
            // 기절 중에는 텔레포트가 막히므로 기절 전에 스폰에서 떨어뜨린다 (병원 = 스폰으로 옮겨졌는지 보려고)
            c.run(() -> online(id).teleport(online(id).getWorld().getSpawnLocation().clone().add(30, 0, 30)));
            set(c, p, "health", 5);
            hit(c, id, 2, null);
            boolean faintedBefore = ph(c, id, "health_fainted").equals("true");
            c.run(p::quit);
            c.sleep(2_000);
            var again = c.join(BOT, ADMIN);
            boolean revived = c.await(() -> online(id) != null && ph(c, id, "health_fainted").equals("false")
                    && ph(c, id, "health_current").equals("100"), 5_000);
            double spawnDistance = c.main(() -> online(id).getLocation().distance(online(id).getWorld().getSpawnLocation()));
            boolean markCleared = c.main(() -> online(id).getPersistentDataContainer().getKeys().stream()
                    .noneMatch(k -> k.getKey().equals("revive_at") || k.getKey().equals("faint")));
            c.await(() -> balance(c, id) < before, 5_000); // 페널티는 비동기 출금
            double after = balance(c, id);
            double expected = before - Math.floor(before * 0.05);
            boolean penalty = before < 0 || Math.abs(after - expected) < 0.01; // Vault 없음이면 판정하지 않음
            c.check("VH-quit-death", "기절 중 접속 종료 → 사망·페널티 5%, 재접속 시 병원(스폰) 체력 100, 표시 지움",
                    faintedBefore && revived && spawnDistance < 3 && markCleared && penalty,
                    "기절=" + faintedBefore + " 부활=" + revived + " 스폰거리=" + spawnDistance + " 표시지움=" + markCleared
                            + " 잔액=" + before + "→" + after + "(기대 " + expected + ")");
            c.sleep(1_500);
            var history = c.command(again, "거래내역", "입출금", T);
            c.check("VH-penalty-history", "거래 내역에 사망 벌금이 그 이름과 금액으로 한 번 남는다", before > 0 && history.stream().filter(line ->
                    line.contains("사망 벌금") && line.contains(String.format("%,d", (long) (before - after)))).count() == 1, history.toString());
        });
    }

    static Player online(UUID id) {
        return Bukkit.getPlayer(id);
    }

    static String ph(Ctx c, UUID id, String key) {
        return c.main(() -> PlaceholderAPI.setPlaceholders(Bukkit.getOfflinePlayer(id), "%shktown_" + key + "%"));
    }

    /** 능력치를 읽을 때까지 값을 정해 본다. */
    static boolean set(Ctx c, Bot bot, String vital, double value) {
        return c.await(() -> Ctx.has(c.command(bot, "shkvitals set " + bot.name + " " + vital + " " + value, vital, 3_000), "정했습니다"), T);
    }

    /** 무적 시간 없이 피해 한 번. */
    static void hit(Ctx c, UUID id, double amount, DamageSource source) {
        c.run(() -> {
            var player = online(id);
            player.setNoDamageTicks(0);
            if (source == null) {
                player.damage(amount);
            } else {
                player.damage(amount, source);
            }
        });
        c.ticks(2);
    }

    /** "바닐라 체력/최대 dead=…" */
    private static String vanilla(Ctx c, UUID id) {
        return c.main(() -> {
            var player = online(id);
            var max = player.getAttribute(Attribute.MAX_HEALTH);
            return player.getHealth() + "/" + (max == null ? "?" : max.getValue()) + " dead=" + player.isDead();
        });
    }

    private static String full(Ctx c, UUID id) {
        return c.main(() -> {
            var max = online(id).getAttribute(Attribute.MAX_HEALTH);
            return (max == null ? 20.0 : max.getValue()) + "/" + (max == null ? "?" : max.getValue()) + " dead=false";
        });
    }

    private static LivingEntity spawnZombie(Ctx c, UUID id) {
        return c.main(() -> {
            var at = online(id).getLocation().clone().add(2, 0, 0);
            var zombie = (LivingEntity) at.getWorld().spawnEntity(at, EntityType.ZOMBIE);
            zombie.setAI(false);
            return zombie;
        });
    }

    private static void damage(Ctx c, Bot p) {
        var id = p.id;
        // 구매 확인창은 이 값과 가격을 숫자로 비교한다. 소수 잔액에서도 쉼표 없는 숫자여야 한다.
        c.scenario("MONEY-balance-text", "메뉴 잔액 비교", () -> {
            var texts = new java.util.ArrayList<String>();
            for (double balance : new double[] {1_000, 1_000.5, 999.99, 1_234_567.25}) {
                c.setBalance(p, balance);
                texts.add(c.main(() -> PlaceholderAPI.setPlaceholders(Bukkit.getOfflinePlayer(id), "%vault_eco_balance%")));
            }
            c.check("MONEY-balance-text", "메뉴 잔액 비교", texts.equals(java.util.List.of("1000", "1000.5", "999.99", "1234567.25")),
                    "값=" + texts);
        });
        c.scenario("VH-damage", REFS, () -> {
            boolean ready = set(c, p, "hunger", 50) && set(c, p, "health", 100); // 배고픔 50: 자연 회복 없음
            hit(c, id, 2, null);                                                       // 일반 2 → 10
            var afterGeneric = ph(c, id, "health_current");
            hit(c, id, 4, DamageSource.builder(DamageType.FALL).build());              // 낙하 4 → 20
            var afterFall = ph(c, id, "health_current");
            // 몹 피해는 난이도를 따른다: 보통에서 그대로, 평화로움에서 0
            var world = c.main(() -> online(id).getWorld());
            var difficulty = c.main(world::getDifficulty);
            c.run(() -> world.setDifficulty(org.bukkit.Difficulty.NORMAL));
            var zombie = spawnZombie(c, id);
            var bite = DamageSource.builder(DamageType.MOB_ATTACK).withDirectEntity(zombie).withCausingEntity(zombie).build();
            hit(c, id, 3, bite);
            var afterMob = ph(c, id, "health_current");
            c.run(() -> world.setDifficulty(org.bukkit.Difficulty.PEACEFUL));
            hit(c, id, 3, bite);
            var peaceful = ph(c, id, "health_current");
            c.run(() -> {
                world.setDifficulty(difficulty);
                zombie.remove();
            });
            c.run(() -> online(id).setAbsorptionAmount(4));                              // 흡수가 있어도 덜 받지 않는다 (QA)
            hit(c, id, 2, null);
            var afterAbsorb = ph(c, id, "health_current");
            var body = vanilla(c, id);
            var expectedBody = full(c, id);
            c.check("VH-damage", "일반·낙하·몹 피해 ×5가 가상 체력에서 깎이고(흡수로 줄지 않음) 바닐라 체력은 가득, HUD 값 일치",
                    ready && afterGeneric.equals("90") && afterFall.equals("70") && afterMob.equals("55") && peaceful.equals("55")
                            && afterAbsorb.equals("45")
                            && body.equals(expectedBody),
                    "준비=" + ready + " 일반=" + afterGeneric + " 낙하=" + afterFall + " 몹=" + afterMob + " 평화로움 몹=" + peaceful + " 흡수중=" + afterAbsorb
                            + " 바닐라=[" + body + "]");
        });
    }

    /** 피 효과: 원인별로 나고 안 나는지, 조각 수, 간격, 보는 사람의 범위. */
    private static void blood(Ctx c, Bot p) {
        var id = p.id;
        c.scenario("VH-blood", REFS, () -> {
            var near = c.join("hblood_near");
            var far = c.join("hblood_far");
            var hidden = c.join("hblood_hidden");
            c.run(() -> {
                var at = online(id).getLocation();
                near.player().teleport(at.clone().add(5, 0, 0));
                hidden.player().teleport(at.clone().add(5, 0, 2));
                far.player().teleport(at.clone().add(60, 0, 0));
                hidden.player().hidePlayer(c.plugin, online(id));
            });
            boolean ready = set(c, p, "hunger", 50) && set(c, p, "health", 100);
            c.ticks(20);
            far.blood.clear();
            hidden.blood.clear();
            var fall = splashed(c, p, near, 4, DamageType.FALL);          // 20 → 6 + 8
            var own = java.util.List.copyOf(p.blood);
            var big = splashed(c, p, near, 13, DamageType.FALL);          // 65 → 6 + 26 = 32, 상한 30
            set(c, p, "health", 100);
            var drown = splashed(c, p, near, 2, DamageType.DROWN);
            var starve = splashed(c, p, near, 2, DamageType.STARVE);
            near.blood.clear();
            hit(c, id, 1, DamageSource.builder(DamageType.FALL).build());
            hit(c, id, 1, DamageSource.builder(DamageType.FALL).build()); // 2틱 뒤라 간격(5틱) 안
            var twice = java.util.List.copyOf(near.blood);
            set(c, p, "health", 5);
            var faint = splashed(c, p, near, 2, DamageType.FALL);         // 이 피해로 기절
            var fainted = ph(c, id, "health_fainted");
            var whileFainted = splashed(c, p, near, 1, DamageType.FALL);  // 기절 체력 20 → 15
            c.check("VH-blood", "피 효과: 낙하에 나고 익사·굶주림에 나지 않음, 피해에 따라 늘고 상한 30, 간격 제한, 기절 중에도 남, 가까운 사람에게만",
                    ready && fall.equals(java.util.List.of(14)) && own.equals(fall) && big.equals(java.util.List.of(30))
                            && drown.isEmpty() && starve.isEmpty() && twice.equals(java.util.List.of(8))
                            && faint.equals(java.util.List.of(10)) && fainted.equals("true") && whileFainted.equals(java.util.List.of(8))
                            && far.blood.isEmpty() && hidden.blood.isEmpty(),
                    "낙하=" + fall + " 본인=" + own + " 큰 낙하=" + big + " 익사=" + drown + " 굶주림=" + starve + " 연속=" + twice + " 기절시킨 피해="
                            + faint + " 기절=" + fainted + " 기절 중=" + whileFainted + " 60블록 밖=" + far.blood + " 다친 사람이 숨겨진 사람=" + hidden.blood);
            c.run(() -> {
                near.quit();
                far.quit();
                hidden.quit();
            });
            set(c, p, "health", 100);
        });
    }

    private static java.util.List<Integer> splashed(Ctx c, Bot hurt, Bot viewer, double amount, DamageType type) {
        c.ticks(10);
        hurt.blood.clear();
        viewer.blood.clear();
        hit(c, hurt.id, amount, DamageSource.builder(type).build());
        return java.util.List.copyOf(viewer.blood);
    }

    private static boolean workStart(Ctx c, UUID id) {
        return c.main(() -> {
            var core = Bukkit.getPluginManager().getPlugin("SHKTown");
            var loader = core.getClass().getClassLoader();
            var event = Class.forName("kr.shkworld.shktown.listener.living.LivingWorkEvent", true, loader);
            @SuppressWarnings({"unchecked", "rawtypes"})
            Object kind = Enum.valueOf((Class) Class.forName("kr.shkworld.shktown.core.vitals.Work", true, loader), "MINING");
            return (Boolean) event.getMethod("start", Player.class, kind.getClass(), String.class).invoke(null, online(id), kind, "");
        });
    }

    /**
     * 기절하면 몸을 쓸 수 없다 (프리알파 결과 75). 이동은 서버 위치뿐 아니라 클라이언트가 받는 위치 교정까지 본다: 교정이 오지 않으면
     * 본인 화면에서는 걸어 다닌다. 개발자가 OP로 시험하므로 OP 봇을 쓴다.
     */
    private static void downed(Ctx c) {
        c.scenario("VH-downed", "프리알파 결과 75", () -> {
            var p = c.join("vh_downed");
            settle(c);
            c.run(() -> p.player().setOp(true));
            c.give(p, "shktown:farming_carrot", 4);
            c.run(() -> p.player().openInventory(Bukkit.createInventory(null, 27)));
            boolean open = c.main(() -> p.player().getOpenInventory().getTopInventory().getSize() == 27);
            set(c, p, "health", 0);
            boolean fainted = c.await(() -> ph(c, p.id, "health_fainted").equals("true"), 5_000);
            boolean shut = c.main(() -> p.player().getOpenInventory().getTopInventory().getSize() != 27);
            c.check("VH-downed-open-chest", "기절하는 순간 열려 있던 상자 창이 닫힌다", open && fainted && shut,
                    "열려 있었음=" + open + " 닫힘=" + shut);
            c.ticks(5);

            var before = c.main(() -> p.player().getLocation().clone());
            c.run(p.corrections::clear);
            for (int i = 0; i < 5; i++) {
                c.run(() -> p.sendMove(0.2, 0));
                c.ticks(2);
            }
            double moved = c.main(() -> p.player().getLocation().distance(before));
            var corrected = java.util.List.copyOf(p.corrections);
            boolean told = corrected.size() == 5 && corrected.stream().allMatch(at -> at.distance(before.toVector()) < 0.01);
            float speed = c.main(p.player()::getWalkSpeed);
            double jump = c.main(() -> p.player().getAttribute(org.bukkit.attribute.Attribute.JUMP_STRENGTH).getValue());
            c.check("VH-downed-move", "기절하면 제자리에 있고, 움직이려 할 때마다 클라이언트에도 위치 교정이 간다",
                    fainted && moved < 0.01 && told && speed == 0 && jump == 0,
                    "이동=" + moved + " 교정=" + corrected.size() + "/5 " + corrected + " 걷기 속도=" + speed + " 점프=" + jump);

            boolean lying = c.main(() -> p.player().getPose()) == org.bukkit.entity.Pose.SWIMMING;
            boolean clicked = c.main(() -> {
                var event = new org.bukkit.event.inventory.InventoryClickEvent(p.player().getOpenInventory(),
                        org.bukkit.event.inventory.InventoryType.SlotType.CONTAINER, 9,
                        org.bukkit.event.inventory.ClickType.LEFT, org.bukkit.event.inventory.InventoryAction.PICKUP_ALL);
                return event.callEvent();
            });
            boolean opened = c.main(() -> {
                p.player().openInventory(Bukkit.createInventory(null, 27));
                return p.player().getOpenInventory().getTopInventory().getSize() == 27;
            });
            c.run(p.player()::closeInventory);
            boolean dropped = c.main(() -> {
                var item = p.player().getWorld().dropItem(p.player().getLocation(), new org.bukkit.inventory.ItemStack(org.bukkit.Material.STICK));
                var event = new org.bukkit.event.player.PlayerDropItemEvent(p.player(), item);
                event.callEvent();
                item.remove();
                return !event.isCancelled();
            });
            boolean swapped = c.main(() -> new org.bukkit.event.player.PlayerSwapHandItemsEvent(p.player(),
                    new org.bukkit.inventory.ItemStack(org.bukkit.Material.STICK), new org.bukkit.inventory.ItemStack(org.bukkit.Material.STICK))
                    .callEvent());
            c.check("VH-downed-hands", "기절하면 쓰러진 자세로 보이고, 소지품 옮기기·버리기·손 바꾸기·창 열기가 막힌다",
                    lying && !clicked && !opened && !dropped && !swapped,
                    "쓰러진 자세=" + lying + " 클릭됨=" + clicked + " 창 열림=" + opened + " 버려짐=" + dropped + " 손 바뀜=" + swapped);

            var blocked = new java.util.ArrayList<String>();
            for (var line : new String[] {"송금", "스마트폰", "거래", "minecraft:help", "spawn"}) {
                var said = typed(c, p, line, "기절한 상태");
                if (Ctx.has(said, "기절한 상태")) {
                    blocked.add(line);
                }
            }
            var call = typed(c, p, "119", "구급대원");
            boolean reported = !Ctx.has(call, "기절한 상태") && !Ctx.has(call, "사용법");
            c.check("VH-downed-commands", "기절하면 OP도 명령을 쓸 수 없고, 119 신고만 된다", blocked.size() == 5 && reported,
                    "막힌 명령=" + blocked + " 119=" + call);

            var up = typed(c, p, "shkvitals set vh_downed health 100 시험", "health");
            boolean awake = c.await(() -> ph(c, p.id, "health_fainted").equals("false"), 5_000);
            c.ticks(3);
            boolean standing = c.main(() -> p.player().getPose()) == org.bukkit.entity.Pose.STANDING
                    && c.main(() -> p.player().getWalkSpeed()) == 0.2f
                    && c.main(() -> p.player().getAttribute(org.bukkit.attribute.Attribute.JUMP_STRENGTH).getValue()) > 0;
            c.run(() -> p.sendMove(0.2, 0));
            c.ticks(2);
            double walked = c.main(() -> p.player().getLocation().distance(before));
            c.check("VH-downed-up", "운영자는 기절 중에도 체력 명령을 쓸 수 있고, 깨어나면 다시 서서 걷는다", awake && standing && walked > 0.1,
                    "깨어남=" + awake + " 선 자세와 속도=" + standing + " 걸은 거리=" + walked + " " + up);
            c.run(() -> p.player().setOp(false));
            c.run(p::quit);
        });
    }

    /** 채팅창에 직접 친 명령. 명령을 막는 이벤트까지 실제 경로를 탄다. */
    private static java.util.List<String> typed(Ctx c, Bot p, String line, String expect) {
        c.run(p::take);
        c.run(() -> p.player().chat("/" + line));
        c.await(() -> p.saw(expect), 2_000);
        return c.main(p::take);
    }

    private static void noDeath(Ctx c, Bot p, AtomicInteger deaths) {
        var id = p.id;
        c.scenario("VH-nodeath", REFS, () -> {
            set(c, p, "hunger", 50);
            set(c, p, "health", 5);
            hit(c, id, 2, null); // 10 > 5 → 0HP
            var current = ph(c, id, "health_current");
            var fainted = ph(c, id, "health_fainted");
            var faintHealth = ph(c, id, "health_faint_current");
            var seconds = ph(c, id, "health_faint_seconds");
            var body = vanilla(c, id);
            c.check("VH-nodeath", "0HP에서 실제 사망 없이 기절, 기절 체력 20, 제한 5분(구급대원 0명)",
                    current.equals("0") && fainted.equals("true") && faintHealth.equals("20") && !seconds.isEmpty()
                            && Integer.parseInt(seconds) > 280 && Integer.parseInt(seconds) <= 300 && deaths.get() == 0
                            && body.endsWith("dead=false"),
                    "체력=" + current + " 기절=" + fainted + " 기절체력=" + faintHealth + " 남은초=" + seconds + " 사망이벤트=" + deaths.get()
                            + " 바닐라=[" + body + "]");

            // 기절 중 제한 (health.yml faint.block 기본값: 모두 켬)
            p.take();
            c.run(() -> online(id).chat("기절 중 채팅"));
            boolean chatBlocked = c.await(() -> p.saw("채팅할 수 없습니다"), 5_000);
            Location before = c.main(() -> online(id).getLocation().clone());
            c.run(() -> p.sendMove(1.5, 0));
            c.ticks(2);
            double moved = c.main(() -> online(id).getLocation().distance(before));
            boolean teleported = c.main(() -> online(id).teleport(before.clone().add(20, 0, 0),
                    org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.COMMAND));
            double afterTeleport = c.main(() -> online(id).getLocation().distance(before));
            boolean workBlocked = !workStart(c, id);
            var zombie = spawnZombie(c, id);
            var zombieHealth = c.main(() -> { // 햇빛에 타는 피해가 끼지 않게 같은 틱에 잰다
                double untouched = zombie.getHealth();
                zombie.damage(4, online(id));
                return new double[] {untouched, zombie.getHealth()};
            });
            double zombieBefore = zombieHealth[0];
            double zombieAfter = zombieHealth[1];
            c.run(zombie::remove);
            c.check("VH-faint-block", "기절 중 채팅·이동·명령 텔레포트·생활 작업·공격 차단 (채팅은 기획, 나머지는 [임시] 설정)",
                    chatBlocked && moved < 0.01 && !teleported && afterTeleport < 0.01 && workBlocked && zombieAfter == zombieBefore,
                    "채팅차단=" + chatBlocked + " 이동거리=" + moved + " 텔레포트=" + teleported + "(" + afterTeleport + ")"
                            + " 작업차단=" + workBlocked + " 좀비체력=" + zombieBefore + "→" + zombieAfter);

            // 기절 중 피해는 기절 체력에서: 20 → 10 → 0 이면 실제 사망 없이 병원(스폰) 부활 100
            hit(c, id, 2, null);
            var faintLeft = ph(c, id, "health_faint_current");
            c.run(() -> online(id).setFireTicks(200)); // 불이 붙은 채 사망해도 부활 뒤에는 꺼져 있어야 한다 (QA)
            hit(c, id, 2, null);
            boolean revived = c.await(() -> ph(c, id, "health_fainted").equals("false"), 3_000);
            var after = ph(c, id, "health_current");
            int fire = c.main(() -> online(id).getFireTicks());
            c.check("VH-faint-death", "기절 체력 0이면 실제 사망 없이 부활 체력 100",
                    faintLeft.equals("10") && revived && after.equals("100") && deaths.get() == 0 && fire <= 0
                            && vanilla(c, id).endsWith("dead=false"),
                    "기절체력=" + faintLeft + " 부활=" + revived + " 체력=" + after + " 불=" + fire + " 사망이벤트=" + deaths.get());
        });
    }

    private static boolean cancelled(Ctx c, UUID id, RegainReason reason) {
        return c.main(() -> {
            var event = new EntityRegainHealthEvent(online(id), 1.0, reason);
            Bukkit.getPluginManager().callEvent(event);
            return event.isCancelled();
        });
    }

    /** 붕대를 우클릭하면 쓰는 동안 진행 막대와 남은 시간이 보이고, 끝나면 한 장이 준다 (프리알파 재검증 74). */
    private static void bandage(Ctx c, Bot p) {
        c.scenario("VH-bandage", "프리알파 재검증 74", () -> {
            String item = "shktown:crafting_bandage";
            c.clearInventory(p);
            set(c, p, "health", 50);
            c.run(() -> p.player().getInventory().setItemInMainHand(Ctx.item(item, 2)));
            c.run(p::take);
            WorkbenchPhases.rightClickAir(c, p);
            c.ticks(70); // 4초 가운데 3.5초
            var bars = c.main(p::take).stream().filter(line -> line.startsWith("[bar] ") && line.contains("치료 중")).distinct().toList();
            int during = c.count(p, item);
            boolean used = c.await(() -> c.count(p, item) == 1, T);
            c.check("VH-bandage", "쓰는 동안 움직이는 진행 막대, 끝나면 한 장 소모", bars.size() >= 4 && during == 2 && used,
                    "막대 " + bars.size() + "가지, 처음 " + (bars.isEmpty() ? "" : bars.getFirst()) + ", 끝 " + (bars.isEmpty() ? "" : bars.getLast())
                            + ", 쓰는 중 " + during + "장, 다 쓴 뒤 줄어듦=" + used);
        });
    }

    private static void regen(Ctx c, Bot p) {
        var id = p.id;
        EnchantPhases.calm(c, p); // 회복을 재는 1분 동안 몬스터에 맞으면 값이 달라진다
        c.scenario("VH-regen", REFS, () -> {
            // health.yml natural-regen: 배고픔·목마름 80 이상일 때 10초마다 1씩 30까지
            set(c, p, "hunger", 79);
            set(c, p, "health", 10);
            c.sleep(12_000);
            var notFull = ph(c, id, "health_current");
            set(c, p, "hunger", 90);
            c.sleep(12_000);
            int rising = Integer.parseInt(ph(c, id, "health_current"));
            set(c, p, "health", 29.9);
            c.sleep(12_000);
            var capped = ph(c, id, "health_current");
            c.sleep(12_000);
            var stays = ph(c, id, "health_current");
            set(c, p, "health", 50);
            c.sleep(12_000);
            var above = ph(c, id, "health_current");
            boolean vanillaBlocked = cancelled(c, id, RegainReason.SATIATED) && cancelled(c, id, RegainReason.REGEN);
            c.check("VH-regen", "배고픔 79면 회복 없음, 90이면 회복하다 30에서 멈춤(넘은 값은 그대로), 바닐라 회복 취소",
                    notFull.equals("10") && rising > 10 && capped.equals("30") && stays.equals("30") && above.equals("50")
                            && vanillaBlocked,
                    "배고픔79=" + notFull + " 배고픔90=" + rising + " 상한=" + capped + "→" + stays + " 50유지=" + above
                            + " 바닐라취소=" + vanillaBlocked);
        });
    }
}
