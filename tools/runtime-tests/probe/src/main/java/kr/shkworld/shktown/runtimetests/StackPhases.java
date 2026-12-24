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
                    Map.entry(WorkbenchPhases.WOOD_CERT, 1),
                    // 값이 빠져 64까지 쌓이던 품목 (2026-12-23). 도면은 낱개마다 남은 기회가 달라 1이다 (CRAFT-REQ-014)
                    Map.entry("shktown:recycling_plastic", 20), Map.entry("shktown:crafting_bandage", 20),
                    Map.entry("shktown:crafting_hammer_d", 20), Map.entry("shktown:crafting_lockpick_old", 20),
                    Map.entry("shktown:gunsmith_ammo_357", 20), Map.entry("shktown:service_premium_pass", 20),
                    Map.entry("shktown:blueprint_axe_e", 1), Map.entry("shktown:cityhall_uniform_chest", 1),
                    Map.entry("shktown:police_taser", 1), Map.entry("shktown:cooking_license", 1),
                    Map.entry("shktown:mining_pickaxe_d", 1),
                    // 기획 문서에 따로 정한 값
                    Map.entry("shktown:transit_train_ticket", 10), Map.entry("shktown:cityhall_taxi_ticket", 16));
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

        // 창을 닫을 때 커서에 든 물건은 서버가 가방에 넣고, 자리가 없으면 버린다. 버리기 금지가 그 물건을 없애면 안 된다.
        c.scenario("ST-cursor", "S13 버리기 금지", () -> {
            c.clearInventory(p);
            c.run(() -> closeHolding(p.player(), LOG_E, HELD));
            int room = c.count(p, LOG_E);
            var other = c.join("stk_other");
            var full = closeFull(c, p, other, LOG_E);
            c.check("ST-cursor", "커서에 든 채 창 닫기: 자리가 있으면 가방으로, 없으면 발밑에 떨어지고 본인만 줍는다", room == HELD && full.ok(),
                    "빈 칸 있음=" + room + " / 가득 참 " + full);

            c.clearInventory(p);
            c.run(() -> {
                fill(p.player());
                p.player().getInventory().setItem(0, Ctx.item(LOG_E, 5));
            });
            c.run(() -> p.player().dropItem(false));
            c.run(() -> p.player().dropItem(true));
            int kept = c.count(p, LOG_E);
            boolean outside = c.main(() -> {
                p.player().setItemOnCursor(Ctx.item(LOG_E, 1));
                var click = new org.bukkit.event.inventory.InventoryClickEvent(p.player().getOpenInventory(),
                        org.bukkit.event.inventory.InventoryType.SlotType.OUTSIDE, -999, org.bukkit.event.inventory.ClickType.LEFT,
                        org.bukkit.event.inventory.InventoryAction.DROP_ALL_CURSOR);
                org.bukkit.Bukkit.getPluginManager().callEvent(click);
                p.player().setItemOnCursor(null);
                return click.isCancelled();
            });
            c.check("ST-drop", "가방이 가득 차도 Q, Ctrl+Q, 창 밖 클릭은 그대로 막힌다", kept == 5 && outside, "Q 뒤 남은 수=" + kept + " 창 밖 막힘=" + outside);
            c.clearInventory(p);
            c.run(other::quit);
        });

        c.scenario("ST-gift", REFS, () -> {
            c.clearInventory(p);
            c.console("shkgift give " + p.name + " " + LOG_E + " 45 0 stack");
            c.sleep(1_500);
            var said = c.commandAny(p, "선물함 모두받기", T, "받았", "없습니다", "부족");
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
            c.console("shkpro grant " + p.name + " woodworking " + Ctx.ADMIN_REASON);
            c.sleep(1_000);
            c.console("shkpro equip " + p.name + " woodworking " + Ctx.ADMIN_REASON);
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

        // 나무열매→상자 교환은 제거 확정 (D-001). 옛 이름·새 이름 모두 교환하지 않고, 표시 이름(POL-051)은 그대로.
        c.scenario("ST-exchange", "POLICIES-POL-051, D-001", () -> {
            c.clearInventory(p);
            c.console("shklicense give " + p.name + " woodcutting");
            c.sleep(1_000);
            c.give(p, APPLE, 10);
            var old = c.commandAny(p, "벌목교환 사과", T, "교환했", "부족", "없", "사용법");
            var now = c.commandAny(p, "벌목교환 나무열매", T, "교환했", "부족", "없", "사용법");
            int apples = c.count(p, APPLE), boxes = c.count(p, BOX);
            String name = c.main(() -> net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                    .serialize(Ctx.item(APPLE, 1).effectiveName()));
            c.check("ST-exchange", "상자 교환 제거, 표시 이름", !Ctx.has(old, "교환했") && !Ctx.has(now, "교환했")
                            && apples == 10 && boxes == 0 && name.equals("나무 열매"),
                    "사과=" + old + " 나무열매=" + now + " 남은 열매=" + apples + " 상자=" + boxes + " 이름=" + name);
            c.clearInventory(p);
        });

        // 도축 입장권 거래 가능 (개발자 결정 2026-12-16). 이전 형식(소유자 PDC + 거래 불가 표식)은 아이템을 바꾸지 않고 거래 가능으로 본다.
        // 입장 장수 = 구매자와 무관하게 가진 전부, 센 장수만큼 차감. 다른 거래 불가 아이템(서류·증명서)은 그대로 막는다.
        c.scenario("SLT-tradable", "SLAUGHTER-DEC-003·006 (2026-12-16 개정)", () -> {
            c.clearInventory(p);
            var result = c.main(() -> {
                var tickets = Class.forName("kr.shkworld.shktown.service.living.SlaughterTickets");
                var owned = tickets.getDeclaredMethod("owned", Player.class);
                var take = tickets.getDeclaredMethod("take", Player.class, int.class);
                owned.setAccessible(true);
                take.setAccessible(true);
                var fresh = Ctx.item("shktown:slaughter_ticket", 1);
                var legacy = Ctx.item("shktown:slaughter_ticket", 2);
                legacy.editMeta(meta -> meta.getPersistentDataContainer().set(
                        new org.bukkit.NamespacedKey("shktown", "ticket_owner"),
                        org.bukkit.persistence.PersistentDataType.STRING, java.util.UUID.randomUUID().toString()));
                kr.shkworld.shktown.service.item.Untradable.mark(legacy);
                var deed = kr.shkworld.shktown.service.item.Untradable.mark(Ctx.item(LOG_E, 1));
                var player = p.player();
                player.getInventory().setItem(0, fresh);
                player.getInventory().setItem(1, legacy);
                int before = (int) owned.invoke(null, player);
                boolean tooMany = (boolean) take.invoke(null, player, 4);
                int afterRefused = (int) owned.invoke(null, player);
                boolean taken = (boolean) take.invoke(null, player, 3);
                int after = (int) owned.invoke(null, player);
                return kr.shkworld.shktown.service.item.Untradable.is(fresh) + "/"
                        + kr.shkworld.shktown.service.item.Untradable.is(legacy) + "/"
                        + kr.shkworld.shktown.service.item.Untradable.is(deed) + " " + before + " " + tooMany + " "
                        + afterRefused + " " + taken + " " + after;
            });
            c.check("SLT-tradable", "새·이전 입장권 거래 가능, 타인 구매분도 입장에 사용, 다른 거래 불가 유지",
                    result.equals("false/false/true 3 false 3 true 0"),
                    "거래불가(새/이전/다른 표식 아이템) 장수 4장차감 남음 3장차감 남음 = " + result);
            c.clearInventory(p);
        });
        quitHolding(c, "ST-quit", LOG_E, false);
        quitHolding(c, "ST-quit-phone", "shktown:service_smartphone", true);
        FontPhases.run(c);
        PrefPhases.run(c);
        HudPlaceholderPhases.run(c);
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

    private static final int HELD = 5;

    /** 가득 찬 가방으로 커서에 물건을 든 채 창을 닫은 결과. */
    record Dropped(int ground, int toOther, int whileFull, int back, boolean hopper) {
        boolean ok() {
            return ground == HELD && toOther == 0 && whileFull == 0 && back == HELD && hopper;
        }

        @Override
        public String toString() {
            return "바닥=" + ground + " 남이 주운 수=" + toOther + " 가득 찬 채 주운 수=" + whileFull + " 빈 칸 뒤 주운 수=" + back + " 호퍼 막힘=" + hopper;
        }
    }

    private static void closeHolding(Player player, String id, int amount) {
        player.openInventory(org.bukkit.Bukkit.createInventory(null, 27));
        player.setItemOnCursor(Ctx.item(id, amount));
        player.closeInventory();
    }

    private static void fill(Player player) {
        for (int slot = 0; slot < 36; slot++) {
            player.getInventory().setItem(slot, new ItemStack(Material.STONE, 64));
        }
    }

    /** 회수하거나 압수할 물건을 커서에 든 채 가득 찬 가방으로 창을 닫는다. 그 물건은 가방에 남고 돌 한 묶음이 본인 것으로 떨어져야 한다. */
    static void staysInBag(Ctx c, Bot bot, String check, String id) {
        var result = c.main(() -> {
            var player = bot.player();
            var saved = player.getInventory().getStorageContents();
            near(player).forEach(Item::remove);
            fill(player);
            closeHolding(player, id, 1);
            var ground = near(player);
            var fell = ground.stream().map(drop -> drop.getItemStack().getType() + "x" + drop.getItemStack().getAmount()
                    + (player.getUniqueId().equals(drop.getOwner()) ? " 본인" : " 주인 없음")).toList();
            int bag = Ctx.count(player, id);
            int stones = java.util.Arrays.stream(player.getInventory().getStorageContents())
                    .filter(item -> item != null && item.getType() == Material.STONE).mapToInt(ItemStack::getAmount).sum();
            ground.forEach(Item::remove);
            player.getInventory().setStorageContents(saved);
            return "가방=" + bag + " 돌=" + stones + " 바닥=" + fell;
        });
        c.check(check, "S13 버리기 금지", result.equals("가방=1 돌=" + 35 * 64 + " 바닥=[STONEx64 본인]"),
                "가득 찬 가방으로 창을 닫아도 가방에 남고 일반 물건이 대신 떨어진다: " + id + " " + result);
    }

    /**
     * 작업 칸이나 커서에 물건을 둔 채 접속을 끊고 다시 들어와 가방과 바닥을 센다. 서버는 커서를 저장 전에, 본인 작업 칸은 저장 뒤에
     * 비운다. 어느 쪽이든 없어지거나 늘어난 물건이 없어야 하고, {@code keeps}인 물건은 가방에 있어야 한다.
     */
    static void quitHolding(Ctx c, String check, String id, boolean keeps) {
        c.scenario(check, "S13 버리기 금지", () -> {
            var wrong = new ArrayList<String>();
            var seen = new ArrayList<String>();
            for (boolean full : new boolean[] {true, false}) {
                for (var place : List.of("작업 칸", "커서", "둘 다")) {
                    int held = place.equals("둘 다") ? 2 : 1;
                    int stones = (full ? 36 : 30) * 64;
                    c.run(() -> {
                        var bot = Bot.join("stk_quit", org.bukkit.Bukkit.getWorlds().getFirst(), c.plugin);
                        var player = bot.player();
                        near(player).forEach(Item::remove);
                        fill(player);
                        for (int slot = 0; !full && slot < 6; slot++) {
                            player.getInventory().setItem(slot, null);
                        }
                        if (!place.equals("커서")) {
                            player.getOpenInventory().getTopInventory().setItem(1, Ctx.item(id, 1));
                        }
                        if (!place.equals("작업 칸")) {
                            player.setItemOnCursor(Ctx.item(id, 1));
                        }
                        bot.quit();
                    });
                    c.ticks(5);
                    var result = c.main(() -> {
                        var bot = Bot.join("stk_quit", org.bukkit.Bukkit.getWorlds().getFirst(), c.plugin);
                        var player = bot.player();
                        var ground = near(player).stream().map(Item::getItemStack).toList();
                        int bag = Ctx.count(player, id);
                        int down = ground.stream().filter(item -> id.equals(CustomItems.id(item))).mapToInt(ItemStack::getAmount).sum();
                        int bagStones = stones(java.util.Arrays.asList(player.getInventory().getStorageContents()));
                        int downStones = stones(ground);
                        near(player).forEach(Item::remove);
                        player.getInventory().clear();
                        bot.quit();
                        var text = (full ? "가득" : "여유") + " " + place + ": 가방 " + bag + " 바닥 " + down + ", 돌 가방 " + bagStones
                                + " 바닥 " + downStones;
                        if (bag + down != held || bagStones + downStones != stones || (keeps || !full) && down > 0) {
                            wrong.add(text);
                        }
                        return text;
                    });
                    seen.add(result);
                }
            }
            c.check(check, "S13 버리기 금지", wrong.isEmpty(), "물건을 둔 채 접속을 끊어도 없어지거나 늘지 않는다. 잘못된 것 " + wrong + " / 전체 " + seen);
        });
    }

    /** 서버를 끄는 순간의 상태: 이름, 물건, 가방이 가득 찼는지, 작업 칸에 두었는지(아니면 커서). */
    private record Holding(String name, String id, boolean full, boolean grid) {}

    private static final List<Holding> HOLDINGS = List.of(
            new Holding("stk_stop1", "shktown:service_smartphone", true, true),
            new Holding("stk_stop2", "shktown:service_smartphone", false, false),
            new Holding("stk_stop3", "shktown:theft_vinyl_bag", true, false),
            new Holding("stk_stop4", "shktown:theft_vinyl_bag", false, true),
            new Holding("stk_stop5", LOG_E, true, true),
            new Holding("stk_stop6", LOG_E, false, true));

    /**
     * 접속해 있는 채로 서버를 정지한다. 접속 종료보다 플러그인이 먼저 꺼지는 경로다. {@code bag-stop}이 물건을 둔 채 끝나면
     * 프로브가 서버를 정지하고, {@code after-bag-stop}이 다시 들어와 센다.
     */
    static String stop(Ctx c) {
        boolean before = c.phase.equals("bag-stop");
        c.scenario(before ? "ST-stop-setup" : "ST-stop", "S13 버리기 금지", () -> {
            var seen = new ArrayList<String>();
            boolean right = true;
            for (int i = 0; i < HOLDINGS.size(); i++) {
                var holding = HOLDINGS.get(i);
                var player = c.join(holding.name()).player();
                int stones = (holding.full() ? 36 : 30) * 64;
                if (before) {
                    int x = 300 + 20 * i;
                    c.run(() -> {
                        var world = player.getWorld();
                        player.teleport(new org.bukkit.Location(world, x + 0.5, world.getHighestBlockYAt(x, 0) + 1, 0.5));
                    });
                    c.ticks(5);
                    c.run(() -> {
                        near(player).forEach(Item::remove);
                        fill(player);
                        for (int slot = 0; !holding.full() && slot < 6; slot++) {
                            player.getInventory().setItem(slot, null);
                        }
                        if (holding.grid()) {
                            player.getOpenInventory().getTopInventory().setItem(1, Ctx.item(holding.id(), 1));
                        } else {
                            player.setItemOnCursor(Ctx.item(holding.id(), 1));
                        }
                    });
                } else {
                    c.ticks(40); // 바닥의 물건이 있는 청크를 읽을 때까지
                }
                int[] count = c.main(() -> {
                    var ground = near(player).stream().map(Item::getItemStack).toList();
                    return new int[] {Ctx.count(player, holding.id()),
                            ground.stream().filter(item -> holding.id().equals(CustomItems.id(item))).mapToInt(ItemStack::getAmount).sum(),
                            stones(java.util.Arrays.asList(player.getInventory().getStorageContents())), stones(ground)};
                });
                right &= before ? count[0] + count[1] == 0 && count[2] == stones && count[3] == 0
                        : count[0] + count[1] == 1 && count[2] + count[3] == stones && (count[0] == 1 || holding.full() && holding.id().equals(LOG_E));
                seen.add(holding + ": 가방 " + count[0] + " 바닥 " + count[1] + ", 돌 가방 " + count[2] + " 바닥 " + count[3]);
            }
            c.check(before ? "ST-stop-setup" : "ST-stop", "S13 버리기 금지", right, (before ? "정지 전 가방 " : "작업 칸이나 커서에 물건을 둔 채 서버를 정지해도 없어지거나 늘지 않고, 휴대폰과 도난품은 가방에 남는다 ") + seen);
        });
        return "stop";
    }

    private static int stones(List<ItemStack> items) {
        return items.stream().filter(item -> item != null && item.getType() == Material.STONE).mapToInt(ItemStack::getAmount).sum();
    }

    /** 가방을 돌로 채우고 커서에 물건을 든 채 창을 닫은 뒤 남과 본인이 차례로 줍게 한다. 가방은 처음대로 되돌린다. */
    private static Dropped closeFull(Ctx c, Bot owner, Bot other, String id) {
        return c.main(() -> {
            var player = owner.player();
            var inventory = player.getInventory();
            var saved = inventory.getStorageContents();
            near(player).forEach(Item::remove);
            fill(player);
            closeHolding(player, id, HELD);
            var ground = near(player).stream().filter(drop -> id.equals(CustomItems.id(drop.getItemStack()))).toList();
            int count = ground.stream().mapToInt(drop -> drop.getItemStack().getAmount()).sum();
            int others = Ctx.count(other.player(), id);
            touch(ground, other.player());
            int toOther = Ctx.count(other.player(), id) - others;
            boolean hopper = ground.stream().allMatch(drop -> !new org.bukkit.event.inventory.InventoryPickupItemEvent(
                    org.bukkit.Bukkit.createInventory(null, org.bukkit.event.inventory.InventoryType.HOPPER), drop).callEvent());
            touch(ground, player);
            int whileFull = Ctx.count(player, id);
            inventory.setItem(0, null);
            touch(ground, player);
            int back = Ctx.count(player, id);
            ground.forEach(Item::remove);
            inventory.setStorageContents(saved);
            return new Dropped(count, toOther, whileFull, back, hopper);
        });
    }

    /** 바닥의 물건에 몸이 닿았을 때 서버가 하는 줍기. */
    private static void touch(List<Item> ground, Player player) {
        for (var drop : ground) {
            drop.setPickupDelay(0);
            if (drop.isValid()) {
                ((org.bukkit.craftbukkit.entity.CraftItem) drop).getHandle()
                        .playerTouch(((org.bukkit.craftbukkit.entity.CraftPlayer) player).getHandle());
            }
        }
    }

    static int sum(List<Integer> list) {
        return list.stream().mapToInt(Integer::intValue).sum();
    }

    static int max(List<Integer> list) {
        return list.stream().mapToInt(Integer::intValue).max().orElse(0);
    }
}
