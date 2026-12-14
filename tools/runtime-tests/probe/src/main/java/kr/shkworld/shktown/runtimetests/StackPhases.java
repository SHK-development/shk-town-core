package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.LOG_E;
import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.LUMBER_E;
import static kr.shkworld.shktown.runtimetests.Phases.T;

import cn.superiormc.ultimateshop.managers.ConfigManager;
import cn.superiormc.ultimateshop.methods.Product.BuyProductMethod;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import org.bukkit.Material;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * 최대 스택 20 (POLICIES-POL-057, item-stack.md)과 기획 협의 반영(나무열매 교환 이름) 변경 범위 검증.
 * 20개를 넘는 묶음이 지급 경로(직접 지급·선물함·상점 구매·작업대 생산)에서 생기지 않는지 본다.
 */
final class StackPhases {
    static final String REFS = "POLICIES-POL-057";
    static final String APPLE = "shktown:logging_apple";
    static final String BOX = "shktown:logging_box";

    private StackPhases() {}

    static String run(Ctx c) {
        var p = c.join("stk_bot");
        c.clearInventory(p);

        c.scenario("ST-def", REFS, () -> {
            var expect = Map.ofEntries(Map.entry(LOG_E, 20), Map.entry("shktown:mining_coal", 20),
                    Map.entry("shktown:fishing_perch", 20), Map.entry("shktown:farming_tomato_seeds", 20),
                    Map.entry("shktown:slaughter_raw_beef", 20), Map.entry("shktown:facility_water", 20),
                    Map.entry(LUMBER_E, 20), Map.entry("shktown:smelting_iron_ingot", 20), Map.entry(APPLE, 20),
                    Map.entry("shktown:logging_axe_basic", 1), Map.entry("shktown:logging_license", 1),
                    Map.entry(WorkbenchPhases.WOOD_CERT, 1));
            var wrong = new ArrayList<String>();
            c.run(() -> expect.forEach((id, max) -> {
                int got = Ctx.item(id, 1).getMaxStackSize();
                if (got != max) {
                    wrong.add(id + "=" + got);
                }
            }));
            c.check("ST-def", REFS, wrong.isEmpty(), "기대와 다른 최대 스택: " + wrong + " (검사 " + expect.size() + "종)");
        });

        c.scenario("ST-give", REFS, () -> {
            c.clearInventory(p);
            int dropped = c.main(() -> CustomItems.give(p.player(), Ctx.item(LOG_E, 45)));
            var stacks = stacks(c, p, LOG_E);
            c.check("ST-give", "보상 지급 CustomItems.give", dropped == 0 && sum(stacks) == 45 && max(stacks) <= 20,
                    "묶음=" + stacks + " 드롭=" + dropped);
        });

        c.scenario("ST-partial", REFS, () -> {
            c.clearInventory(p);
            c.run(() -> p.player().getInventory().setItem(0, Ctx.item(LOG_E, 15)));
            int dropped = c.main(() -> CustomItems.give(p.player(), Ctx.item(LOG_E, 30)));
            var stacks = stacks(c, p, LOG_E);
            c.check("ST-partial", "부분 스택 15에 30개 지급", dropped == 0 && sum(stacks) == 45 && max(stacks) <= 20,
                    "묶음=" + stacks + " 드롭=" + dropped);
        });

        c.scenario("ST-full", REFS, () -> {
            c.clearInventory(p);
            var ground = new ArrayList<Integer>();
            var returned = new int[1];
            c.run(() -> {
                var player = p.player();
                for (int slot = 1; slot < 36; slot++) {
                    player.getInventory().setItem(slot, new ItemStack(Material.STONE, 64));
                }
                near(player).forEach(Item::remove);
                returned[0] = CustomItems.give(player, Ctx.item(LOG_E, 45));
                for (var drop : near(player)) {
                    if (LOG_E.equals(CustomItems.id(drop.getItemStack()))) {
                        ground.add(drop.getItemStack().getAmount());
                    }
                    drop.remove();
                }
            });
            var stacks = stacks(c, p, LOG_E);
            c.check("ST-full", "빈 칸 1개에 45개 지급: 20 지급·25 드롭",
                    returned[0] == 25 && sum(stacks) == 20 && sum(ground) == 25 && max(stacks) <= 20 && max(ground) <= 20,
                    "인벤토리=" + stacks + " 바닥=" + ground + " 반환=" + returned[0]);
            c.clearInventory(p);
        });

        c.scenario("ST-gift", REFS, () -> {
            c.clearInventory(p);
            c.console("shkgift give " + p.name + " " + LOG_E + " 45 0 stack");
            c.sleep(1_500);
            var said = c.commandAny(p, "선물함 모두받기", T, "받았습니다", "없습니다", "부족");
            c.await(() -> Ctx.count(p.player(), LOG_E) >= 45, T);
            var stacks = stacks(c, p, LOG_E);
            c.check("ST-gift", "선물함 1~64개 지급", sum(stacks) == 45 && max(stacks) <= 20,
                    said + " 묶음=" + stacks);
        });

        c.scenario("ST-shop", REFS, () -> {
            c.clearInventory(p);
            c.setBalance(p, 100_000);
            String status = c.main(() -> {
                var shop = ConfigManager.configManager.getShop("shk_woodworking");
                return shop == null ? "상점 없음"
                        : BuyProductMethod.startBuy(shop.getProduct("A"), p.player(), true, false, 45).getStatus().name();
            });
            var stacks = stacks(c, p, LUMBER_E);
            c.check("ST-shop", "UltimateShop 다량 구매", status.equals("DONE") && sum(stacks) == 45 && max(stacks) <= 20,
                    status + " 묶음=" + stacks);
        });

        c.scenario("ST-workbench", REFS, () -> {
            c.clearInventory(p);
            c.console("shkpro grant " + p.name + " woodworking");
            c.sleep(1_000);
            c.console("shkpro equip " + p.name + " woodworking");
            c.sleep(1_000);
            c.give(p, LUMBER_E, 18);
            c.give(p, LOG_E, 40);
            boolean opened = WorkbenchPhases.openHeadless(c, p, "woodworking_basic");
            WorkbenchPhases.startRecipe(c, p, "lumber_e");
            c.await(() -> WorkbenchPhases.wbInt(c, p, "produced") >= 4 || WorkbenchPhases.wb(c, p, "state").equals("stopped"), 20_000);
            c.console("shkworkbench close " + p.name);
            var stacks = stacks(c, p, LUMBER_E);
            c.check("ST-workbench", "작업대 생산물", opened && sum(stacks) > 20 && max(stacks) <= 20,
                    "열림=" + opened + " 생산=" + WorkbenchPhases.wb(c, p, "produced") + " 묶음=" + stacks);
        });

        c.scenario("ST-exchange", "POLICIES-POL-051", () -> {
            c.clearInventory(p);
            c.console("shklicense give " + p.name + " woodcutting");
            c.sleep(1_000);
            c.give(p, APPLE, 10);
            var old = c.commandAny(p, "벌목교환 사과", T, "교환했습니다", "부족", "없", "사용법");
            var now = c.commandAny(p, "벌목교환 나무열매", T, "교환했습니다", "부족", "없", "사용법");
            int apples = c.count(p, APPLE), boxes = c.count(p, BOX);
            String name = c.main(() -> net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                    .serialize(Ctx.item(APPLE, 1).effectiveName()));
            c.check("ST-exchange", "옛 이름·새 이름 교환, 표시 이름", Ctx.has(old, "교환했습니다") && Ctx.has(now, "교환했습니다")
                            && apples == 0 && boxes == 2 && name.equals("나무 열매"),
                    "사과=" + old + " 나무열매=" + now + " 남은 열매=" + apples + " 상자=" + boxes + " 이름=" + name);
            c.clearInventory(p);
        });
        FontPhases.run(c);
        PrefPhases.run(c);
        return "stop";
    }

    private static List<Item> near(Player player) {
        return player.getNearbyEntities(6, 6, 6).stream()
                .filter(Item.class::isInstance).map(Item.class::cast).toList();
    }

    static List<Integer> stacks(Ctx c, Bot bot, String id) {
        return c.main(() -> {
            var out = new ArrayList<Integer>();
            for (var stack : bot.player().getInventory().getStorageContents()) {
                if (stack != null && !stack.isEmpty() && id.equals(CustomItems.id(stack))) {
                    out.add(stack.getAmount());
                }
            }
            return out;
        });
    }

    static int sum(List<Integer> list) {
        return list.stream().mapToInt(Integer::intValue).sum();
    }

    static int max(List<Integer> list) {
        return list.stream().mapToInt(Integer::intValue).max().orElse(0);
    }
}
