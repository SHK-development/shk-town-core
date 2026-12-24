package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.Phases.T;

import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Pig;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/**
 * 버프 합산과 판정 연결 (core/buffs.md). 시험용 출처 하나를 Core의 합산 창구에 더해 값을 바꿔 가며, 확률을 0%·100%로 두어 결과를
 * 확정적으로 확인한다. 채집·농사·도축·절도·감정의 판정식은 단위 시험이 맡고 여기서는 작업대와 능력치만 본다.
 */
final class BuffPhases {
    private static final String REFS = "buffs.md";
    private static final String LOG = "shktown:log_e";
    private static final String LUMBER = "shktown:woodworking_lumber_e";

    private BuffPhases() {}

    static String run(Ctx c) {
        var values = new ConcurrentHashMap<String, Double>();
        c.run(() -> addSource(values));
        WorkbenchPhases.resetBots(c, "buffbot");
        var p = c.join("buffbot", "shktown.vitals.admin");
        c.run(() -> {
            p.player().setGameMode(GameMode.SURVIVAL);
            p.player().setInvulnerable(true);
        });
        c.clearInventory(p);
        vitals(c, p, values);
        list(c, p);
        melee(c, p, values);
        workbench(c, p, values);
        return "stop";
    }

    /** 음식 버프와 나란히 더해지는 출처. 효과 이름 → 값. */
    private static void addSource(Map<String, Double> values) {
        try {
            var core = Bukkit.getPluginManager().getPlugin("SHKTown");
            var field = core.getClass().getDeclaredField("livingJobs");
            field.setAccessible(true);
            var living = field.get(core);
            var sources = living.getClass().getMethod("buffs").invoke(living);
            var type = Class.forName("kr.shkworld.shktown.core.vitals.BuffLookup", true, core.getClass().getClassLoader());
            var source = Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) ->
                    method.getName().equals("total") ? values.getOrDefault(args[1].toString(), 0.0) : null);
            sources.getClass().getMethod("add", type).invoke(sources, source);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String vital(Ctx c, Bot bot, String key) {
        return HealthPhases.ph(c, bot.id, key);
    }

    private static void vitals(Ctx c, Bot p, Map<String, Double> values) {
        c.scenario("BF-vitals", REFS, () -> {
            HealthPhases.set(c, p, "hunger", 100);
            HealthPhases.set(c, p, "health", 50);
            values.putAll(Map.of("MAX_HEALTH", 14.0, "MAX_HUNGER", 10.0));
            boolean raised = c.await(() -> vital(c, p, "health").equals("57/114") && vital(c, p, "hunger").endsWith("/110"), T);
            var grown = vital(c, p, "health") + " " + vital(c, p, "hunger");
            values.clear();
            boolean trimmed = c.await(() -> vital(c, p, "health").equals("50/100") && vital(c, p, "hunger").endsWith("/100"), T);
            c.check("BF-max", "최대 체력 +14·최대 허기 +10: 체력은 비율을 유지하고(50 → 57 → 50), 허기는 최대치만 바뀐다",
                    raised && trimmed,
                    "늘어남=" + raised + " " + grown + " 사라짐=" + vital(c, p, "health") + " " + vital(c, p, "hunger"));

            HealthPhases.set(c, p, "hunger", 50);
            values.put("RESTORE_HUNGER", 50.0);
            c.run(() -> Bukkit.getPluginManager().callEvent(new PlayerItemConsumeEvent(p.player(),
                    Ctx.item("shktown:facility_hardtack", 1), EquipmentSlot.HAND)));
            c.ticks(2);
            var ate = vital(c, p, "hunger_current");
            values.clear();
            c.check("BF-restore", "건빵 5에 허기 회복량 +50% → 7 (7.5 버림)", ate.equals("57"), "50 → " + ate);

            HealthPhases.set(c, p, "hunger", 100);
            HealthPhases.set(c, p, "thirst", 100);
            HealthPhases.set(c, p, "health", 20);
            values.put("REGEN", 3.0);
            boolean four = c.await(() -> vital(c, p, "health_current").equals("24"), 15_000);
            HealthPhases.set(c, p, "health", 28);
            boolean capped = c.await(() -> vital(c, p, "health_current").equals("30"), 15_000);
            values.clear();
            c.check("BF-regen", "자연회복 1 + 3 = 4, 28에서는 30까지만", four && capped, "20→24=" + four + " 28→30=" + capped);
        });
    }

    /** 본인 인벤토리의 제작 결과 칸에 뜨는 버프 목록. */
    private static void list(Ctx c, Bot p) {
        c.scenario("BF-list", REFS, () -> {
            boolean before = shown(c, p).isEmpty();
            c.console("shkvitals buff " + p.name + " extra_wood_35 754 " + Ctx.ADMIN_REASON);
            boolean appeared = c.await(() -> shown(c, p).contains("벌목 추가 획득 +3.5%p") && shown(c, p).contains("12:"), T);
            var text = shown(c, p);
            var brief = vital(c, p, "buff_1_short");
            int taken = c.main(() -> {
                int kept = 0;
                for (var type : new org.bukkit.event.inventory.ClickType[] {org.bukkit.event.inventory.ClickType.LEFT,
                        org.bukkit.event.inventory.ClickType.SHIFT_LEFT, org.bukkit.event.inventory.ClickType.DROP}) {
                    var click = new org.bukkit.event.inventory.InventoryClickEvent(p.player().getOpenInventory(),
                            org.bukkit.event.inventory.InventoryType.SlotType.RESULT, 0, type,
                            org.bukkit.event.inventory.InventoryAction.PICKUP_ALL);
                    kept += click.callEvent() ? 0 : 1;
                }
                return 3 - kept;
            });
            c.run(() -> grid(p).setMatrix(new ItemStack[] {new ItemStack(org.bukkit.Material.STICK), null, null, null}));
            boolean aside = c.await(() -> shown(c, p).isEmpty(), T);
            c.run(() -> grid(p).setMatrix(new ItemStack[4]));
            boolean back = c.await(() -> shown(c, p).contains("켜진 버프"), T);
            c.check("BF-list", "버프가 켜지면 제작 결과 칸에 이름과 남은 시간이 뜨고, 꺼낼 수 없고, 제작 칸에 물건을 올리면 비켜 준다",
                    before && appeared && brief.equals("12분") && taken == 0 && aside && back,
                    "처음 빈 칸=" + before + " [" + text + "] 짧은 시간=" + brief + " 꺼냄=" + taken + " 비켜 줌=" + aside + " 다시 뜸=" + back);
        });
    }

    private static org.bukkit.inventory.CraftingInventory grid(Bot p) {
        return (org.bukkit.inventory.CraftingInventory) p.player().getOpenInventory().getTopInventory();
    }

    /** 제작 결과 칸의 이름과 설명. 비어 있으면 빈 글. */
    private static String shown(Ctx c, Bot p) {
        return c.main(() -> {
            var item = grid(p).getResult();
            if (item == null || item.isEmpty()) {
                return "";
            }
            var plain = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText();
            var text = new StringBuilder(plain.serialize(item.effectiveName()));
            item.lore().forEach(line -> text.append(" / ").append(plain.serialize(line)));
            return text.toString();
        });
    }

    private static void melee(Ctx c, Bot p, Map<String, Double> values) {
        c.scenario("BF-melee", REFS, () -> {
            double plain = punch(c, p);
            values.put("DAMAGE_MELEE", 3.0);
            double buffed = punch(c, p);
            values.clear();
            c.check("BF-melee", "맨손 피해에 근접 공격력 +3", Math.abs(buffed - Math.floor(plain + 3)) < 0.01, plain + " → " + buffed);
        });
    }

    private static double punch(Ctx c, Bot p) {
        LivingEntity target = c.main(() -> {
            p.player().getInventory().setItemInMainHand(null);
            return p.player().getWorld().spawn(p.player().getLocation().add(1, 0, 0), Pig.class, pig -> pig.setAI(false));
        });
        c.ticks(25);
        double lost = c.main(() -> {
            double before = target.getHealth();
            p.player().attack(target);
            return before - target.getHealth();
        });
        c.run(target::remove);
        return lost;
    }

    /** 한 번 생산한다. 반환: 결과물이 늘어난 수. 남은 원목은 호출자가 센다. */
    private static int craft(Ctx c, Bot p) {
        int before = c.count(p, LUMBER);
        WorkbenchPhases.openHeadless(c, p, "woodworking_basic");
        WorkbenchPhases.startRecipe(c, p, "lumber_e");
        c.await(() -> WorkbenchPhases.wbInt(c, p, "produced") + WorkbenchPhases.wbInt(c, p, "failed") >= 1, 20_000);
        c.command(p, "작업대 닫기", null, 500);
        c.await(() -> WorkbenchPhases.wb(c, p, "state").equals("closed"), T);
        return c.count(p, LUMBER) - before;
    }

    private static double duration(Ctx c, Bot p) {
        WorkbenchPhases.openHeadless(c, p, "woodworking_basic");
        c.command(p, "작업대 레시피 lumber_e", null, 300);
        double seconds = Double.parseDouble(WorkbenchPhases.wb(c, p, "duration"));
        c.command(p, "작업대 닫기", null, 500);
        c.await(() -> WorkbenchPhases.wb(c, p, "state").equals("closed"), T);
        return seconds;
    }

    private static void workbench(Ctx c, Bot p, Map<String, Double> values) {
        c.scenario("BF-workbench", REFS, () -> {
            c.console("shkpro grant " + p.name + " woodworking " + Ctx.ADMIN_REASON);
            c.await(() -> c.count(p, WorkbenchPhases.WOOD_CERT) == 1, T);
            WorkbenchPhases.useCertificate(c, p, WorkbenchPhases.WOOD_CERT, "장착했", "부족", "효력");
            c.clearInventory(p);

            double plain = duration(c, p);
            values.put("WORKTIME_PROCESS", 100.0);
            double half = duration(c, p);
            c.check("BF-time", "작업시간 감소율 100%면 시간이 절반", plain > 0 && Math.abs(half - plain / 2) <= 0.1, plain + "초 → " + half + "초");

            c.give(p, LOG, 8);
            values.putAll(Map.of("SUCCESS_PROCESS", 100.0, "EXTRA_PROCESS", 100.0, "DOUBLE_PROCESS", 100.0,
                    "KEEP_PROCESS", 100.0, "XP_PROFESSIONAL", 50.0, "XP_ALL", 50.0));
            long xp = WorkbenchPhases.xp(c, p, "woodworking");
            int made = craft(c, p);
            int logs = c.count(p, LOG);
            boolean gained = c.await(() -> WorkbenchPhases.xp(c, p, "woodworking") - xp == made, T);
            long xpGain = WorkbenchPhases.xp(c, p, "woodworking") - xp;
            c.check("BF-success", "성공: (1 + 1) × 2 = 4개, 재료 8개 보존, 경험치 2 → 4 (한 번 이상 돌면 4의 배수)",
                    made >= 4 && made % 4 == 0 && logs == 8 && gained,
                    "결과물 +" + made + " 원목=" + logs + " 경험치 +" + xpGain);

            c.clearInventory(p);
            c.give(p, LOG, 8);
            values.remove("KEEP_PROCESS");
            c.run(() -> {
                var inventory = p.player().getInventory();
                for (int slot = 0; slot < 36; slot++) {
                    var stack = inventory.getItem(slot);
                    if (stack == null || stack.isEmpty()) {
                        inventory.setItem(slot, new ItemStack(org.bukkit.Material.DIRT, 64));
                    }
                }
                // 원목이 있던 칸은 비면 결과물이 들어갈 자리가 된다. 결과물 19개를 두면 1개만 더 들어간다
                var filled = Ctx.item(LUMBER, 1);
                filled.setAmount(filled.getMaxStackSize() - 1);
                inventory.setItem(35, filled);
                var second = new ItemStack(org.bukkit.Material.DIRT, 64);
                inventory.setItemInOffHand(second);
            });
            c.give(p, LOG, 8); // 두 번째 묶음은 같은 칸에 쌓여 첫 생산 뒤에도 칸이 비지 않는다
            int limited = craft(c, p);
            c.check("BF-space", "늘어난 수량을 받을 칸이 없으면 기본 수량만 준다", limited == 1, "결과물 +" + limited);

            c.clearInventory(p);
            c.give(p, LOG, 8);
            values.clear();
            values.putAll(Map.of("SUCCESS_PROCESS", -100.0, "PROTECT_PROCESS", 20.0, "EXTRA_PROCESS", 100.0));
            int failed = craft(c, p);
            c.check("BF-protect", "실패: 파괴 확률 20% − 20%p = 0이라 재료가 모두 남고 결과물은 없다",
                    failed == 0 && c.count(p, LOG) == 8, "결과물 +" + failed + " 원목=" + c.count(p, LOG));
            values.clear();
        });
    }
}
