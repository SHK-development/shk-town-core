package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.Phases.T;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.ItemStack;

/**
 * 장비 착용·사망·보관 (core/equipment.md). 장비 품목은 아직 없어서 run.ps1이 있는 아이템을 이 시험 서버의 equipment.yml에만 장비로
 * 적는다. 확인하는 것은 규칙과 아이템 수의 보존이고, 화면 모양과 외형은 실제 클라이언트로 본다.
 */
final class EquipmentPhases {
    private static final String REFS = "equipment.md";
    private static final String BOT = "equipbot";
    /** 의류, 머리, 최대 체력 +10 */
    static final String HAT = "shktown:woodworking_lumber_d";
    /** 의류, 겉옷+상의, 최대 체력 +20 */
    private static final String COAT = "shktown:woodworking_lumber_c";
    /** 의류, 상의 */
    static final String SHIRT = "shktown:log_a";
    /** 의류, 눈+코+입, 최대 체력 +5 */
    static final String MASK = "shktown:facility_hardtack";
    /** 악세사리, 눈. 겹쳐 쌓이는 아이템 */
    private static final String GLASSES = "shktown:log_e";
    /** 결혼반지, 약지 */
    static final String RING = "shktown:woodworking_lumber_e";

    /** 이 시험 서버에서만 쓰는 부활권 아이템 (run.ps1) */
    private static final String REVIVE = "shktown:log_d";

    private static final String TOOL = "shktown:logging_axe_e";
    private static final String REPAIR_TICKET = "shktown:repair_protection";
    private static final org.bukkit.NamespacedKey REPAIR_COUNT = new org.bukkit.NamespacedKey("shktown", "repair_count");

    private EquipmentPhases() {}

    static String run(Ctx c) {
        if (c.phase.equals("after-equipment")) {
            afterRestart(c);
            return "stop";
        }
        var p = join(c);
        c.run(() -> p.player().setGameMode(GameMode.SURVIVAL));
        EnchantPhases.calm(c, p); // 깨어나는 자리에 몬스터가 있으면 기절이 되풀이된다
        wear(c, p);
        armor(c, p);
        menu(c, p);
        presets(c, p);
        desk(c, p);
        toolProtection(c, p);
        repairButtons(c, p);
        var next = EnchantPhases.run(c, p);
        death(c, next);
        var last = rejoin(c, next);
        beforeRestart(c, last);
        return "stop";
    }

    private static Bot join(Ctx c) {
        return join(c, BOT);
    }

    static Bot join(Ctx c, String name) {
        var bot = c.join(name, "shktown.equipment.admin", "shktown.vitals.admin");
        c.run(() -> Bukkit.getScheduler().runTaskTimer(c.plugin, task -> {
            if (Bukkit.getPlayer(bot.id) != bot.player()) {
                task.cancel(); // 나갔거나 다시 접속했다
            } else {
                bot.detectEquipment();
            }
        }, 1, 1));
        return bot;
    }

    /** {@code /shkequip show}의 줄. */
    private static List<String> show(Ctx c, Bot p) {
        return c.command(p, "shkequip show " + BOT, "착용 장비", T);
    }

    private static boolean wearing(List<String> show, String item, String state) {
        return show.stream().anyMatch(line -> line.contains(item) && line.contains(state));
    }

    private static int worn(List<String> show) {
        return (int) show.stream().filter(line -> line.startsWith("- ") && !line.startsWith("- 보이는 모습")).count();
    }

    static String max(Ctx c, Bot p) {
        var health = HealthPhases.ph(c, p.id, "health");
        return health.substring(health.indexOf('/') + 1);
    }

    static List<String> hold(Ctx c, Bot p, String item, int amount, String command, String expect) {
        c.run(() -> {
            p.player().getInventory().setHeldItemSlot(0);
            p.player().getInventory().setItem(0, item == null ? null : Ctx.item(item, amount));
        });
        c.ticks(3);
        return c.command(p, command, expect, T);
    }

    private static ItemStack at(Ctx c, Bot p, int slot) {
        return c.main(() -> {
            var item = p.player().getInventory().getItem(slot);
            return item == null ? ItemStack.empty() : item.clone();
        });
    }

    private static void wear(Ctx c, Bot p) {
        c.scenario("EQ-wear", REFS, () -> {
            c.clearInventory(p);
            var on = hold(c, p, MASK, 1, "장비 착용", "착용했습니다");
            var shown = show(c, p);
            boolean buffed = c.await(() -> max(c, p).equals("105"), T);
            c.check("EQ-wear", "마스크를 착용하면 소지품에서 사라지고 눈·코·입을 차지하며 최대 체력 +5",
                    Ctx.has(on, "착용했습니다") && c.count(p, MASK) == 0 && wearing(shown, MASK, "10/10")
                            && Ctx.has(shown, "눈, 코, 입") && buffed, shown + " 최대체력=" + max(c, p));

            var blocked = hold(c, p, GLASSES, 3, "장비 착용", "차지한 부위");
            c.check("EQ-blocked", "마스크를 쓴 채 안경은 거절, 아이템은 그대로 3개", Ctx.has(blocked, "눈")
                    && c.count(p, GLASSES) == 3 && worn(show(c, p)) == 1, blocked.toString());

            var off = c.command(p, "장비 해제 입", "벗었습니다", T);
            c.check("EQ-off", "차지한 부위 아무 곳으로나 벗을 수 있고 아이템 1개가 돌아오며 효과가 사라진다", Ctx.has(off, "벗었습니다")
                    && c.count(p, MASK) == 1 && worn(show(c, p)) == 0 && c.await(() -> max(c, p).equals("100"), T),
                    off + " 최대체력=" + max(c, p));

            var split = c.command(p, "장비 착용", "착용했습니다", T);
            c.check("EQ-stack", "겹친 안경 3개에서 하나만 착용", Ctx.has(split, "착용했습니다") && c.count(p, GLASSES) == 2
                    && wearing(show(c, p), GLASSES, "10/10"), "남은 안경=" + c.count(p, GLASSES));
            c.run(() -> {
                for (int slot = 0; slot < 36; slot++) {
                    p.player().getInventory().setItem(slot, new ItemStack(Material.STONE, 64));
                }
            });
            var full = c.command(p, "장비 해제 눈", "빈 칸", T);
            c.check("EQ-off-full", "소지품이 가득 차면 벗지 않는다", Ctx.has(full, "빈 칸") && worn(show(c, p)) == 1, full.toString());
            c.clearInventory(p);
            c.command(p, "장비 해제 눈", "벗었습니다", T);
        });
    }

    /** 장비창을 거치지 않고 갑옷 칸에 들어온 경우. 인벤토리 API로 직접 넣는다: 우클릭·숫자키·발사기도 결과는 같은 칸 변경이다. */
    private static void armor(Ctx c, Bot p) {
        c.scenario("EQ-armor", REFS, () -> {
            c.clearInventory(p);
            c.run(() -> p.player().getInventory().setHelmet(Ctx.item(HAT, 1)));
            boolean buffed = c.await(() -> max(c, p).equals("110"), T);
            var hat = at(c, p, 39);
            var shown = show(c, p);
            c.check("EQ-armor", "모자를 갑옷 칸에 바로 넣어도 착용으로 보고 효과를 준다. 원본은 갑옷 칸 하나",
                    buffed && worn(shown) == 1 && wearing(shown, HAT, "10/10") && hat.getItemMeta().isUnbreakable()
                            && c.count(p, HAT) == 0, shown + " 최대체력=" + max(c, p));

            // 같은 번호의 사본(인벤토리 복원으로 생길 수 있다)
            c.run(() -> p.player().getInventory().setItem(0, hat));
            c.command(p, "장비 해제 머리", "벗었습니다", T);
            c.run(() -> p.player().getInventory().clear());
            c.run(() -> p.player().getInventory().setHelmet(hat));
            c.ticks(3);

            c.run(() -> p.player().getInventory().setLeggings(Ctx.item(MASK, 1)));
            boolean returned = c.await(() -> Ctx.count(p.player(), MASK) == 1, T);
            c.check("EQ-armor-wrong", "마스크를 하의 칸에 넣으면 소지품으로 돌려준다", returned && at(c, p, 37).isEmpty()
                    && worn(show(c, p)) == 1, "하의칸=" + at(c, p, 37).getType());

            c.clearInventory(p);
            hold(c, p, SHIRT, 1, "장비 착용", "착용했습니다");
            c.run(() -> p.player().getInventory().setChestplate(Ctx.item(COAT, 1)));
            boolean refused = c.await(() -> Ctx.count(p.player(), COAT) == 1, T);
            c.check("EQ-armor-overlap", "상의를 입은 채 겉옷+상의 장비를 갑옷 칸에 넣으면 나중 것을 돌려준다", refused
                    && at(c, p, 38).isEmpty() && wearing(show(c, p), SHIRT, "10/10"), show(c, p).toString());
            c.command(p, "장비 해제 상의", "벗었습니다", T);

            c.clearInventory(p);
            c.run(() -> p.player().getInventory().setChestplate(new ItemStack(Material.IRON_CHESTPLATE)));
            c.ticks(3);
            var plain = hold(c, p, COAT, 1, "장비 착용", "차지한 부위");
            c.check("EQ-armor-plain", "목록에 없는 철 흉갑은 그대로 두고 겉옷 칸만 차지한다", Ctx.has(plain, "겉옷")
                    && at(c, p, 38).getType() == Material.IRON_CHESTPLATE && c.count(p, COAT) == 1, plain.toString());
            c.clearInventory(p);
        });
        c.scenario("EQ-duplicate", REFS, () -> {
            hold(c, p, MASK, 1, "장비 착용", "착용했습니다");
            c.command(p, "장비 해제 눈", "벗었습니다", T);
            var copy = c.main(() -> {
                for (var item : p.player().getInventory().getStorageContents()) {
                    if (item != null) {
                        return item.clone();
                    }
                }
                return ItemStack.empty();
            });
            c.clearInventory(p);
            c.run(() -> p.player().getInventory().setItem(0, copy));
            c.command(p, "장비 착용", "착용했습니다", T);
            c.run(() -> p.player().getInventory().setItem(0, copy));
            var again = c.command(p, "장비 착용", "이미 착용", T);
            c.check("EQ-duplicate", "번호가 같은 사본은 함께 착용할 수 없다", Ctx.has(again, "같은 장비를 이미 착용")
                    && worn(show(c, p)) == 1, again.toString());
            c.clearInventory(p);
            c.command(p, "장비 해제 눈", "벗었습니다", T);
            c.clearInventory(p);
        });
    }

    private static void menu(Ctx c, Bot p) {
        c.scenario("EQ-menu", REFS, () -> {
            c.clearInventory(p);
            c.run(() -> p.player().getInventory().setItem(9, Ctx.item(MASK, 1)));
            c.run(() -> p.player().performCommand("장비"));
            c.ticks(3);
            boolean opened = c.main(() -> p.player().getOpenInventory().getTopInventory().getSize() == 54);
            boolean cancelled = click(c, p, 54, ClickType.SHIFT_LEFT); // 소지품 첫 줄(인벤토리 9번)
            c.ticks(3);
            int afterShift = worn(show(c, p));
            click(c, p, 54, ClickType.LEFT);
            c.ticks(3);
            var on = show(c, p);
            var shown = c.main(() -> p.player().getOpenInventory().getTopInventory().getItem(14));
            boolean noseTaken = c.main(() -> {
                var item = p.player().getOpenInventory().getTopInventory().getItem(23);
                return item != null && Ctx.count(p.player(), MASK) == 0;
            });
            click(c, p, 32, ClickType.LEFT); // 입 칸: 마스크가 차지한 칸
            c.ticks(3);
            var off = show(c, p);
            c.check("EQ-menu", "장비창에서 소지품을 눌러 착용하고, 차지한 칸을 눌러 벗는다. Shift 클릭은 막히고 아무 일도 없다",
                    opened && cancelled && afterShift == 0 && worn(on) == 1 && shown != null && noseTaken && worn(off) == 0
                            && c.count(p, MASK) == 1,
                    "열림=" + opened + " 취소=" + cancelled + " Shift뒤=" + afterShift + " 착용=" + on + " 벗은뒤=" + off
                            + " 마스크=" + c.count(p, MASK));
            c.run(() -> p.player().getInventory().setItem(10, Ctx.item(MASK, 1)));
            c.run(() -> p.player().getInventory().setItem(11, Ctx.item(GLASSES, 1)));
            click(c, p, 55, ClickType.LEFT);
            c.ticks(3);
            click(c, p, 56, ClickType.LEFT);
            c.ticks(3);
            var refused = title(c, p);
            click(c, p, 32, ClickType.LEFT);
            c.ticks(3);
            var cleared = title(c, p);
            c.check("EQ-menu-notice", "실패 이유가 열린 창의 제목에 보이고 다음 동작이 성공하면 원래 제목으로 돌아온다",
                    refused.contains("먼저 착용 중인 장비를") && cleared.contains("착용 장비:"), refused + " / " + cleared);
            c.run(() -> p.player().closeInventory());
            c.clearInventory(p);
        });
    }

    /** 장비창 첫 줄의 프리셋 번호를 누른다. 창은 열어 둔다. */
    static void choose(Ctx c, Bot p, int number) {
        c.run(() -> p.player().performCommand("장비"));
        c.ticks(3);
        click(c, p, number - 1, ClickType.LEFT);
        c.ticks(3);
    }

    /** 이 프리셋에 보관했다고 나오는 줄. 없으면 "". */
    private static String kept(List<String> show, int number) {
        return show.stream().filter(line -> line.startsWith("프리셋 " + number + "번")).findFirst().orElse("");
    }

    private static void openPresets(Ctx c, int count) {
        var file = c.main(() -> Bukkit.getPluginManager().getPlugin("SHKTown").getDataFolder().toPath().resolve("equipment.yml"));
        try {
            Files.writeString(file, Files.readString(file, StandardCharsets.UTF_8)
                    .replaceAll("(?m)^open-presets: .*$", "open-presets: " + count), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        c.console("shktown reload equipment " + Ctx.ADMIN_REASON);
        c.ticks(10);
    }

    private static void presets(Ctx c, Bot p) {
        c.scenario("EQ-preset", REFS + " EQUIP-REQ-080~084", () -> {
            c.clearInventory(p);
            hold(c, p, MASK, 1, "장비 착용", "착용했습니다");
            c.run(() -> p.player().getInventory().setHelmet(Ctx.item(HAT, 1)));
            c.await(() -> max(c, p).equals("115"), T);
            choose(c, p, 2);
            var empty = show(c, p);
            boolean bare = c.main(() -> p.player().getInventory().getHelmet().isEmpty());
            c.check("EQ-preset-store", "2번을 누르면 입던 것이 모두 1번에 들어가고 효과가 사라진다. 가방에는 들어오지 않는다",
                    worn(empty) == 0 && bare && kept(empty, 1).contains(MASK) && kept(empty, 1).contains(HAT)
                            && c.count(p, MASK) + c.count(p, HAT) == 0 && c.await(() -> max(c, p).equals("100"), T),
                    empty + " 최대체력=" + max(c, p));

            hold(c, p, GLASSES, 1, "장비 착용", "착용했습니다");
            die(c, p);
            choose(c, p, 1);
            var back = show(c, p);
            c.check("EQ-preset-swap", "1번으로 돌아오면 그대로 입고, 보관하는 동안 사망한 것은 닳지 않는다. 입고 있던 2번 장비만 닳았다",
                    worn(back) == 2 && wearing(back, MASK, "10/10") && wearing(back, HAT, "10/10") && kept(back, 1).isEmpty()
                            && kept(back, 2).contains(GLASSES) && c.await(() -> max(c, p).equals("115"), T), back + " 최대체력=" + max(c, p));

            choose(c, p, 4);
            var refused = title(c, p);
            choose(c, p, 1);
            c.check("EQ-preset-locked", "잠긴 4번은 창 안의 안내와 함께 거절되고 지금 번호를 다시 눌러도 그대로다",
                    refused.contains("아직 사용할 수 없는") && show(c, p).equals(back), refused + " / " + show(c, p));

            openPresets(c, 1);
            choose(c, p, 2);
            var taken = title(c, p);
            var after = show(c, p);
            c.check("EQ-preset-take", "다시 잠긴 번호를 누르면 보관한 장비를 가방으로 한 번 꺼내고 입은 것은 그대로다",
                    taken.contains("가방으로 꺼냈") && kept(after, 2).isEmpty() && c.count(p, GLASSES) == 1 && worn(after) == 2,
                    taken + " / " + after + " 안경=" + c.count(p, GLASSES));
            openPresets(c, 3);

            c.run(() -> p.player().closeInventory());
            c.command(p, "장비 해제 입", "벗었습니다", T);
            c.command(p, "장비 해제 머리", "벗었습니다", T);
            c.clearInventory(p);
        });
    }

    private static String title(Ctx c, Bot p) {
        return c.main(() -> titleNow(p));
    }

    static String titleNow(Bot p) {
        return net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                .serialize(p.player().getOpenInventory().title());
    }

    static boolean click(Ctx c, Bot p, int raw, ClickType type) {
        return c.main(() -> {
            var view = p.player().getOpenInventory();
            var event = new InventoryClickEvent(view, InventoryType.SlotType.CONTAINER, raw, type, InventoryAction.PICKUP_ALL);
            Bukkit.getPluginManager().callEvent(event);
            return event.isCancelled();
        });
    }

    // ---------------------------------------------------------------- 수리·인첸트 제거, 부활권 사용

    private static void desk(Ctx c, Bot p) {
        c.scenario("EQ-revive", REFS, () -> {
            c.clearInventory(p);
            durability(c, p, MASK, 0, 10);
            var broken = at(c, p, 0);
            useWith(c, p, REVIVE, broken);
            var revived = pick(c, p, "되살렸습니다");
            c.run(() -> p.player().getInventory().setItem(0, p.player().getInventory().getItem(1)));
            c.run(() -> p.player().getInventory().setItem(1, null));
            c.command(p, "장비 착용", "착용했습니다", T);
            c.check("EQ-revive", "파괴된 장비를 부활권 1개로 되살리면 최대 내구도 8, 내구도 8이고 다시 착용할 수 있다",
                    Ctx.has(revived, "되살렸습니다") && wearing(show(c, p), MASK, "8/8"), revived + " " + show(c, p));
            c.command(p, "장비 해제 눈", "벗었습니다", T);

            c.clearInventory(p);
            durability(c, p, MASK, 0, 2);
            useWith(c, p, REVIVE, at(c, p, 0));
            var dead = pick(c, p, null);
            c.check("EQ-revive-dead", "최대 내구도가 2면 되살릴 수 없고 부활권도 그대로", !Ctx.has(dead, "되살렸습니다")
                    && c.count(p, REVIVE) == 2, dead + " 남은 부활권=" + c.count(p, REVIVE));
            c.clearInventory(p);
        });
        c.scenario("EQ-repair", REFS, () -> {
            var tries = new Tries();
            for (int i = 0; i < 40 && !(tries.success > 0 && tries.failed > 0); i++) {
                repair(c, p, tries, null);
            }
            c.check("EQ-repair", "의류 수리: 매번 3,000원이 빠지고 국고에 1,500원. 성공하면 +1, 실패하면 그대로이거나 최대 내구도 -1", tries.wrong.isEmpty()
                    && tries.success > 0 && tries.failed > 0, tries.toString());

            var enchanted = EnchantPhases.enchanted(c, p);
            tries = new Tries();
            for (int i = 0; i < 40 && !(tries.success > 0 && tries.failed > 0); i++) {
                repair(c, p, tries, enchanted);
            }
            c.check("EQ-remove-enchant", "인첸트 제거: 같은 비용. 성공하면 인첸트만 사라지고, 실패하면 인첸트가 남고 그대로이거나 최대 내구도 -1",
                    tries.wrong.isEmpty() && tries.success > 0 && tries.failed > 0, tries.toString());

            c.clearInventory(p);
            durability(c, p, MASK, 5, 10);
            c.setBalance(p, 100);
            openStation(c, p);
            click(c, p, 0, ClickType.LEFT);
            c.ticks(3);
            var poor = clickReply(c, p, 15, "돈은 빠지지 않았습니다");
            boolean told = c.await(() -> titleNow(p).contains("비용이 부족해"), T);
            c.check("EQ-repair-poor", "돈이 모자라면 수리되지 않고 잔액과 장비가 그대로이며 창 제목에 이유가 보인다", told && c.balance(p) == 100
                    && state(at(c, p, 0)).contains("5 / 10"), poor + " 잔액=" + c.balance(p) + " " + state(at(c, p, 0)));

            // 확정한 뒤 결과가 나오기 전에 장비가 사라지면 환불한다
            c.setBalance(p, 10_000);
            openStation(c, p);
            click(c, p, 0, ClickType.LEFT);
            c.ticks(3);
            long before = treasury(c);
            long cancelled = cancelled(c, p);
            c.run(() -> {
                var view = p.player().getOpenInventory();
                Bukkit.getPluginManager().callEvent(new InventoryClickEvent(view, InventoryType.SlotType.CONTAINER, 15,
                        ClickType.LEFT, InventoryAction.PICKUP_ALL));
                // 확정은 다음 틱에 처리한다. 그 직후 장비를 치운다
                Bukkit.getScheduler().runTaskLater(c.plugin, () -> p.player().getInventory().setItem(0, null), 1);
            });
            boolean refunded = c.await(() -> cancelled(c, p) == cancelled + 1, 10_000);
            c.check("EQ-repair-gone", "결제하는 사이 장비가 없어지면 돈을 돌려주고 국고에도 들어가지 않는다", refunded
                    && c.await(() -> c.balance(p) == 10_000, T) && treasury(c) == before,
                    "잔액=" + c.balance(p) + " 국고변화=" + (treasury(c) - before));
            c.run(() -> p.player().closeInventory());
            c.clearInventory(p);
        });
    }

    /**
     * 도구 수리의 수리보호권: 누적 성공 1,000회라 실패하면 반드시 파괴 판정이 나온다. 성공하면 보호권이 그대로이고 횟수만 늘며, 파괴
     * 판정이면 보호권 1장만 사라진다. 결제하는 사이 보호권이 없어지면 환불하고 장비는 그대로다.
     */
    private static void toolProtection(Ctx c, Bot p) {
        c.scenario("EQ-tool-protect", "REPAIR-REQ-040~043, 045", () -> {
            int success = 0;
            int saved = 0;
            var wrong = new java.util.ArrayList<String>();
            var screens = new java.util.TreeSet<String>();
            openProtected(c, p);
            var details = state(top(c, p, 13)) + " / " + state(top(c, p, 15)) + " / " + state(top(c, p, 22));
            c.check("EQ-tool-screen", "확인 창: 고장·누적 수리, 요금·결제, 실패하면 보호권이 막아 준다는 글, 보호권 사용·보유(개수 2). 확률은 보이지 않는다",
                    details.contains("고장") && details.contains("1,000회") && details.contains("내 지갑") && details.contains("보호권 1장이 막아 줌")
                            && details.contains("2장") && top(c, p, 22).getAmount() == 2 && title(c, p).contains("수리 ")
                            && !(title(c, p) + details).matches("(?s).*(성공|\\d%).*"),
                    title(c, p) + " " + details);
            for (int i = 0; i < 40 && !(success > 0 && saved > 0); i++) {
                openProtected(c, p);
                var reply = clickReply(c, p, 15, "수리 성공", "파괴를 막았습니다", "파괴됐습니다", "무사합니다");
                boolean ok = Ctx.has(reply, "수리 성공");
                boolean kept = Ctx.has(reply, "파괴를 막았습니다");
                boolean paid = c.await(() -> c.balance(p) < 10_000, T);
                var tool = tool(c, p);
                if (!paid || !(ok && tool.equals("1/1001") && c.count(p, REPAIR_TICKET) == 2
                        || kept && tool.equals("0/1000") && c.count(p, REPAIR_TICKET) == 1)) {
                    wrong.add(reply + " 도구=" + tool + " 보호권=" + c.count(p, REPAIR_TICKET) + " 잔액=" + c.balance(p));
                }
                success += ok ? 1 : 0;
                saved += kept ? 1 : 0;
                // 결과는 창 제목에 보인다: 성공하면 선택 창, 막았으면 확인 창에 남는다
                c.await(() -> title(c, p).contains(ok ? "수리 성공" : "보호권 1장을 썼습니다"), T);
                screens.add((ok ? "성공" : "막음") + c.main(() -> p.player().getOpenInventory().getTopInventory().getSize())
                        + (title(c, p).contains(ok ? "수리 성공" : "보호권 1장을 썼습니다") ? "" : " 제목=" + title(c, p)));
                c.run(() -> p.player().closeInventory());
                c.ticks(2);
            }
            c.check("EQ-tool-protect", "성공하면 보호권 그대로, 파괴 판정이면 보호권 1장만 줄고 도구·내구도·누적 횟수 유지",
                    wrong.isEmpty() && success > 0 && saved > 0, "성공 " + success + ", 막음 " + saved + " " + wrong);
            c.check("EQ-tool-result", "결과가 창 제목에 보이고, 성공하면 선택 창(54칸)·막았으면 확인 창(27칸)",
                    screens.equals(java.util.Set.of("성공54", "막음27")), screens.toString());

            openProtected(c, p);
            c.run(() -> {
                Bukkit.getPluginManager().callEvent(new InventoryClickEvent(p.player().getOpenInventory(), InventoryType.SlotType.CONTAINER,
                        15, ClickType.LEFT, InventoryAction.PICKUP_ALL));
                Bukkit.getScheduler().runTaskLater(c.plugin, () -> p.player().getInventory().setItem(1, null), 1);
            });
            c.ticks(60);
            c.check("EQ-tool-protect-gone", "결제하는 사이 보호권이 없어지면 돈을 돌려주고 도구는 그대로", c.await(() -> c.balance(p) == 10_000, 10_000)
                    && tool(c, p).equals("0/1000"), "잔액=" + c.balance(p) + " 도구=" + tool(c, p) + " " + p.messages);
            c.run(() -> p.player().closeInventory());
            c.clearInventory(p);
        });
    }

    /** 수리 창의 나머지 단추: 도구 수리의 보호권 켜기와 끄기, 뒤로. 의류 수리의 수리와 인첸트 제거 바꾸기, 보호권 올리고 빼기, 뒤로. */
    private static void repairButtons(Ctx c, Bot p) {
        c.scenario("EQ-repair-buttons", "REPAIR-REQ-040~043, equipment.md", () -> {
            openProtected(c, p);
            var on = state(top(c, p, 15)) + state(top(c, p, 22));
            click(c, p, 22, ClickType.LEFT);
            c.ticks(3);
            var off = state(top(c, p, 15)) + state(top(c, p, 22));
            click(c, p, 22, ClickType.LEFT);
            c.ticks(3);
            boolean toggled = !on.equals(off) && on.equals(state(top(c, p, 15)) + state(top(c, p, 22)));
            click(c, p, 11, ClickType.LEFT);
            c.ticks(3);
            boolean back = size(c, p) == 54 && !top(c, p, 0).isEmpty();
            boolean kept = c.balance(p) == 10_000 && c.count(p, REPAIR_TICKET) == 2 && tool(c, p).equals("0/1000");
            c.check("EQ-tool-buttons", "도구 수리: 보호권 단추로 끄고 켜며, 뒤로는 고르는 창으로 돌아간다. 돈, 보호권, 도구는 그대로",
                    toggled && back && kept, "켬=[" + on + "] 끔=[" + off + "] 뒤로=" + back + " 그대로=" + kept);
            c.run(() -> p.player().closeInventory());

            var enchanted = EnchantPhases.enchanted(c, p);
            c.clearInventory(p);
            c.setBalance(p, 10_000);
            c.run(() -> {
                p.player().getInventory().setHeldItemSlot(0);
                p.player().getInventory().setItem(0, enchanted.clone());
                p.player().getInventory().setItem(1, Ctx.item(REPAIR_TICKET, 2));
            });
            c.command(p, "shkequip durability " + BOT + " 5 10 " + Ctx.ADMIN_REASON, "바꿨습니다", T);
            var gear = state(at(c, p, 0));
            openStation(c, p);
            click(c, p, 0, ClickType.LEFT);
            c.ticks(3);
            var titles = new java.util.ArrayList<>(List.of(title(c, p)));
            for (int tab : new int[] {23, 21}) {
                click(c, p, tab, ClickType.LEFT);
                c.ticks(3);
                titles.add(title(c, p));
            }
            boolean switched = titles.get(0).contains("수리 3,000원") && titles.get(1).contains("제거 3,000원")
                    && titles.get(2).contains("수리 3,000원");
            click(c, p, 27 + 27 + 1, ClickType.LEFT); // 가방 단축 칸 1번의 보호권
            c.ticks(3);
            boolean placed = top(c, p, 22).getAmount() == 2 && c.count(p, REPAIR_TICKET) == 0;
            click(c, p, 22, ClickType.LEFT);
            c.ticks(3);
            boolean returned = c.count(p, REPAIR_TICKET) == 2;
            click(c, p, 27 + 27 + 1, ClickType.LEFT);
            c.ticks(3);
            boolean again = c.count(p, REPAIR_TICKET) == 0;
            click(c, p, 11, ClickType.LEFT);
            c.ticks(3);
            boolean list = size(c, p) == 54;
            c.run(() -> p.player().closeInventory());
            c.ticks(3);
            boolean same = c.balance(p) == 10_000 && c.count(p, REPAIR_TICKET) == 2 && state(at(c, p, 0)).equals(gear);
            c.check("EQ-desk-buttons", "의류 수리: 수리와 인첸트 제거를 단추로 바꾸고, 보호권을 올렸다 빼고, 뒤로는 고르는 창으로 간다. 닫으면 모두 그대로",
                    switched && placed && returned && again && list && same, "제목=" + titles + " 올림=" + placed + " 뺌=" + returned
                            + " 다시 올림=" + again + " 뒤로=" + list + " 닫은 뒤 그대로=" + same + " 보호권=" + c.count(p, REPAIR_TICKET));
            c.clearInventory(p);
        });
    }

    private static int size(Ctx c, Bot p) {
        return c.main(() -> p.player().getOpenInventory().getTopInventory().getSize());
    }

    /** 누적 1,000회인 고장 난 도구와 보호권 2장을 들고 확인 화면에서 보호권을 켠다. */
    private static void openProtected(Ctx c, Bot p) {
        c.clearInventory(p);
        c.setBalance(p, 10_000);
        c.run(() -> {
            var axe = Ctx.item(TOOL, 1);
            axe.editMeta(org.bukkit.inventory.meta.Damageable.class, meta -> {
                meta.setDamage(meta.hasMaxDamage() ? meta.getMaxDamage() : axe.getType().getMaxDurability());
                meta.getPersistentDataContainer().set(REPAIR_COUNT, org.bukkit.persistence.PersistentDataType.LONG, 1_000L);
            });
            p.player().getInventory().setItem(0, axe);
            p.player().getInventory().setItem(1, Ctx.item(REPAIR_TICKET, 2));
        });
        c.console("shkrepair open station " + BOT);
        c.ticks(3);
        click(c, p, 0, ClickType.LEFT);
        c.ticks(3);
        click(c, p, 22, ClickType.LEFT);
        c.ticks(3);
    }

    private static ItemStack top(Ctx c, Bot p, int slot) {
        return c.main(() -> {
            var item = p.player().getOpenInventory().getTopInventory().getItem(slot);
            return item == null ? ItemStack.empty() : item.clone();
        });
    }

    /** 0번 칸 도구: 내구도가 가득하면 1, 아니면 0 / 누적 성공 횟수. */
    private static String tool(Ctx c, Bot p) {
        var item = at(c, p, 0);
        if (item.isEmpty()) {
            return "없음";
        }
        var meta = (org.bukkit.inventory.meta.Damageable) item.getItemMeta();
        return (meta.getDamage() == 0 ? 1 : 0) + "/" + meta.getPersistentDataContainer().getOrDefault(REPAIR_COUNT,
                org.bukkit.persistence.PersistentDataType.LONG, 0L);
    }

    private static final class Tries {
        private int success;
        private int failed;
        private final List<String> wrong = new java.util.ArrayList<>();

        @Override
        public String toString() {
            return "성공 " + success + ", 실패 " + failed + ", 어긋남 " + wrong;
        }
    }

    /** 수리 한 번을 하고 돈·국고·내구도가 결과와 맞는지 적는다. {@code enchanted}(내구도가 가득한 장비)가 있으면 인첸트 제거다. */
    private static void repair(Ctx c, Bot p, Tries tries, ItemStack enchanted) {
        boolean enchant = enchanted != null;
        c.clearInventory(p);
        if (enchanted != null) {
            c.run(() -> p.player().getInventory().setItem(0, enchanted.clone()));
        } else {
            durability(c, p, MASK, 5, 10);
        }
        c.setBalance(p, 10_000);
        long before = treasury(c);
        openStation(c, p);
        click(c, p, 0, ClickType.LEFT);
        c.ticks(3);
        var reply = clickReply(c, p, 15, enchant ? "인첸트를 제거했습니다" : "수리에 성공했습니다", "실패");
        boolean success = Ctx.has(reply, "제거했습니다") || Ctx.has(reply, "성공했습니다");
        var item = state(at(c, p, 0));
        boolean worn = Ctx.has(reply, "1 줄었습니다");
        var expected = enchant ? (worn ? "9 / 9" : "10 / 10") : success ? "6 / 10" : worn ? "5 / 9" : "5 / 10";
        boolean paid = c.await(() -> c.balance(p) == 7_000 && treasury(c) - before == 1_500, 5_000);
        boolean enchantOk = !enchant || (item.split("최대 체력 \\+", -1).length == 2) == success;
        if (!paid || !item.contains(expected) || !enchantOk || !(success || Ctx.has(reply, "실패"))) {
            tries.wrong.add(reply + " 잔액=" + c.balance(p) + " 국고+" + (treasury(c) - before) + " " + item);
        }
        if (success) {
            tries.success++;
        } else {
            tries.failed++;
        }
        c.run(() -> p.player().closeInventory());
        c.ticks(2);
    }

    private static long cancelled(Ctx c, Bot p) {
        return c.coreScalar("SELECT COUNT(*) FROM economy_transactions WHERE tx_type = 'REPAIR_FEE' AND state = 'CANCELLED'"
                + " AND player_uuid = ?", p.id.toString());
    }

    private static long treasury(Ctx c) {
        return c.coreScalar("SELECT COALESCE(SUM(delta), 0) FROM treasury_entries WHERE account_id = 'treasury'");
    }

    /** 수리 스테이션의 도구 수리 화면에서 의류·악세사리 수리로 넘어간다. */
    private static void openStation(Ctx c, Bot p) {
        c.console("shkrepair open station " + BOT);
        c.ticks(3);
        click(c, p, 49, ClickType.LEFT);
        c.ticks(3);
    }

    /** 아이템 설명의 글자. */
    private static String state(ItemStack item) {
        if (item.isEmpty() || item.lore() == null) {
            return "(없음)";
        }
        var plain = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText();
        return item.lore().stream().map(plain::serialize).collect(java.util.stream.Collectors.joining(" | "));
    }

    /** 0번 칸에 든 아이템 2개를 허공에 우클릭한다. {@code target}은 1번 칸에 둘 장비다. */
    private static void useWith(Ctx c, Bot p, String item, ItemStack target) {
        c.run(() -> {
            var inventory = p.player().getInventory();
            inventory.setHeldItemSlot(0);
            inventory.setItem(0, Ctx.item(item, 2));
            inventory.setItem(1, target);
            Bukkit.getPluginManager().callEvent(new org.bukkit.event.player.PlayerInteractEvent(p.player(),
                    org.bukkit.event.block.Action.RIGHT_CLICK_AIR, inventory.getItem(0), null, org.bukkit.block.BlockFace.SELF,
                    org.bukkit.inventory.EquipmentSlot.HAND));
        });
        c.ticks(3);
    }

    /** 목록의 첫 장비를 고르고 확정한다. */
    private static List<String> pick(Ctx c, Bot p, String expect) {
        click(c, p, 0, ClickType.LEFT);
        c.ticks(3);
        var reply = clickReply(c, p, 15, expect == null ? new String[0] : new String[] {expect});
        c.run(() -> p.player().closeInventory());
        c.ticks(2);
        return reply;
    }

    private static List<String> clickReply(Ctx c, Bot p, int slot, String... expects) {
        int from = p.messages.size();
        click(c, p, slot, ClickType.LEFT);
        if (expects.length == 0) {
            c.ticks(10);
        } else {
            c.await(() -> java.util.Arrays.stream(expects).anyMatch(e -> Ctx.has(since(p, from), e)), T);
        }
        return since(p, from);
    }

    private static List<String> since(Bot p, int from) {
        var all = p.messages;
        return List.copyOf(all.subList(Math.min(from, all.size()), all.size()));
    }

    static void die(Ctx c, Bot p) {
        HealthPhases.set(c, p, "health", 5);
        c.sleep(3_200); // 접속·부활 직후 무적
        HealthPhases.hit(c, p.id, 2, null);
        HealthPhases.hit(c, p.id, 2, null);
        HealthPhases.hit(c, p.id, 2, null);
        c.await(() -> HealthPhases.ph(c, p.id, "health_fainted").equals("false")
                && HealthPhases.ph(c, p.id, "health_current").startsWith("1"), T);
    }

    private static void durability(Ctx c, Bot p, String item, int now, int max) {
        hold(c, p, item, 1, "shkequip durability " + BOT + " " + now + " " + max + " " + Ctx.ADMIN_REASON, "바꿨습니다");
    }

    private static void death(Ctx c, Bot p) {
        c.scenario("EQ-death", REFS, () -> {
            c.clearInventory(p);
            hold(c, p, RING, 1, "장비 착용", "착용했습니다");
            hold(c, p, MASK, 1, "장비 착용", "착용했습니다");
            c.run(() -> p.player().getInventory().setHelmet(Ctx.item(HAT, 1)));
            hold(c, p, GLASSES, 1, "장비 착용", "차지한 부위"); // 소지품에 둔 장비는 닳지 않아야 한다
            die(c, p);
            var shown = show(c, p);
            c.check("EQ-death", "사망하면 착용한 장비만 각각 1 닳고 결혼반지와 소지품은 그대로", wearing(shown, MASK, "9/10")
                    && wearing(shown, HAT, "9/10") && wearing(shown, RING, "10/10") && worn(shown) == 3
                    && c.count(p, GLASSES) == 1, shown.toString());

            c.command(p, "장비 해제 눈", "벗었습니다", T);
            c.command(p, "장비 해제 머리", "벗었습니다", T);
            c.clearInventory(p);
            durability(c, p, MASK, 1, 10);
            c.command(p, "장비 착용", "착용했습니다", T);
            durability(c, p, HAT, 1, 10);
            c.command(p, "장비 착용", "착용했습니다", T);
            var litter = c.main(() -> {
                var items = p.player().getWorld().getEntitiesByClass(org.bukkit.entity.Item.class);
                items.forEach(org.bukkit.entity.Entity::remove);
                return items.stream().map(item -> item.getItemStack().getType() + " x" + item.getItemStack().getAmount()).toList();
            });
            // 빈 칸을 하나만 남긴다: 하나는 소지품, 하나는 보관
            c.run(() -> {
                for (int slot = 1; slot < 36; slot++) {
                    p.player().getInventory().setItem(slot, new ItemStack(Material.STONE, 64));
                }
            });
            die(c, p);
            var broken = show(c, p);
            int carried = c.count(p, MASK) + c.count(p, HAT);
            c.check("EQ-break", "내구도가 0이 되면 벗겨져 빈 칸 하나에 들어가고 나머지는 보관된다. 바닥에 떨어지지 않는다",
                    worn(broken) == 1 && carried == 1 && Ctx.has(broken, "우편 1개") && c.await(() -> max(c, p).equals("100"), T)
                            && dropped(c, p) == 0, broken + " 소지=" + carried + " 최대체력=" + max(c, p)
                            + " 떨어진 것=" + dropped(c, p) + " 전에 있던 것=" + litter);

            var refuse = c.command(p, "장비 착용", "파괴된", T);
            var full = c.command(p, "선물함 모두받기", "부족", T);
            boolean kept = Ctx.has(show(c, p), "우편 1개");
            c.run(() -> p.player().getInventory().setItem(5, null));
            var claimed = c.command(p, "선물함 모두받기", "받았", T);
            c.check("EQ-mail", "파괴된 장비는 착용 거절, 가득 차면 보관 유지, 칸이 생기면 한 번만 받는다", Ctx.has(refuse, "파괴된")
                    && kept && Ctx.has(show(c, p), "우편 0개") && c.count(p, MASK) + c.count(p, HAT) == 2,
                    refuse + " / " + full + " / " + claimed);
            c.command(p, "장비 해제 약지", null, 300);
            c.clearInventory(p);
        });
        c.scenario("EQ-mail-expire", REFS, () -> {
            breakIntoMail(c, p);
            // 갑옷 칸에서 돌려받은 멀쩡한 장비도 우편에 넣는다
            c.run(() -> p.player().getInventory().setLeggings(Ctx.item(HAT, 1)));
            boolean both = c.await(() -> mails(p).size() == 2, T);
            c.clearInventory(p);
            c.run(() -> p.player().performCommand("선물함"));
            boolean opened = c.await(() -> p.player().getOpenInventory().getTopInventory().getSize() == 54
                    && p.player().getOpenInventory().getTopInventory().getItem(1) != null, T);
            expire(c, p); // 화면을 연 뒤 기한이 지났다
            click(c, p, 0, ClickType.LEFT);
            c.ticks(5);
            var after = show(c, p);
            c.check("EQ-mail-expire", "기한이 지난 파괴 장비는 받는 순간에도 지워지고 나오지 않는다. 멀쩡한 장비는 기한 없이 남는다", both && opened
                            && Ctx.has(after, "우편 1개") && c.count(p, MASK) == 0 && c.count(p, HAT) == 0,
                    "둘 다 보관=" + both + " 화면=" + opened + " " + after + " 마스크=" + c.count(p, MASK) + " 모자=" + c.count(p, HAT));
            c.run(() -> p.player().closeInventory());
            c.command(p, "선물함 모두받기", "받았", T);
            c.check("EQ-mail-intact", "남은 장비는 그대로 한 번 받는다", c.count(p, HAT) == 1 && Ctx.has(show(c, p), "우편 0개"),
                    "모자=" + c.count(p, HAT));

            // 기한 안에 받으면 한 번만 나오고, 그 뒤 기한이 지나도 받은 장비는 남는다
            breakIntoMail(c, p);
            c.clearInventory(p);
            c.run(() -> {
                p.player().performCommand("선물함 모두받기");
                p.player().performCommand("선물함 모두받기");
            });
            boolean once = c.await(() -> Ctx.count(p.player(), MASK) == 1, T);
            expire(c, p);
            c.ticks(5);
            c.check("EQ-mail-claim-once", "기한 안에 두 번 눌러 받아도 하나만 나오고 받은 장비는 지워지지 않는다", once && c.count(p, MASK) == 1
                    && Ctx.has(show(c, p), "우편 0개"), "마스크=" + c.count(p, MASK));
            c.clearInventory(p);
        });
    }

    private static final org.bukkit.NamespacedKey MAIL = new org.bukkit.NamespacedKey("shktown", "equipment_mail");
    private static final org.bukkit.NamespacedKey UNTIL = new org.bukkit.NamespacedKey("shktown", "until");

    private static List<org.bukkit.persistence.PersistentDataContainer> mails(Bot p) {
        return p.player().getPersistentDataContainer().getOrDefault(MAIL,
                org.bukkit.persistence.PersistentDataType.LIST.dataContainers(), List.of());
    }

    /** 소지품이 가득 찬 채 마스크를 파괴시켜 우편으로 보낸다. */
    private static void breakIntoMail(Ctx c, Bot p) {
        c.clearInventory(p);
        durability(c, p, MASK, 1, 10);
        c.command(p, "장비 착용", "착용했습니다", T);
        c.run(() -> {
            for (int slot = 0; slot < 36; slot++) {
                p.player().getInventory().setItem(slot, new ItemStack(Material.STONE, 64));
            }
        });
        die(c, p);
        c.await(() -> mails(p).size() == 1, T);
    }

    /** 기한이 있는 우편의 기한을 지난 것으로 바꾼다. */
    private static void expire(Ctx c, Bot p) {
        c.run(() -> {
            var entries = new java.util.ArrayList<>(mails(p));
            for (var entry : entries) {
                if (entry.has(UNTIL)) {
                    entry.set(UNTIL, org.bukkit.persistence.PersistentDataType.LONG, System.currentTimeMillis() - 1);
                }
            }
            if (!entries.isEmpty()) {
                p.player().getPersistentDataContainer().set(MAIL,
                        org.bukkit.persistence.PersistentDataType.LIST.dataContainers(), entries);
            }
        });
    }

    private static int dropped(Ctx c, Bot p) {
        return c.main(() -> p.player().getWorld().getEntitiesByClass(org.bukkit.entity.Item.class).size());
    }

    private static Bot rejoin(Ctx c, Bot p) {
        c.scenario("EQ-rejoin", REFS, () -> {
            c.clearInventory(p);
            c.command(p, "장비 해제 약지", null, 300);
            c.clearInventory(p);
            hold(c, p, MASK, 1, "장비 착용", "착용했습니다");
            c.run(p::quit);
            var back = join(c);
            var shown = show(c, back);
            boolean buffed = c.await(() -> max(c, back).equals("105"), T);
            c.check("EQ-rejoin", "다시 접속해도 장비 하나와 효과가 그대로", worn(shown) == 1 && wearing(shown, MASK, "10/10")
                    && c.count(back, MASK) == 0 && buffed, shown + " 최대체력=" + max(c, back));

            // 기절 중 접속 종료 = 사망: 1만 닳는다
            HealthPhases.set(c, back, "health", 5);
            c.sleep(3_200);
            HealthPhases.hit(c, back.id, 2, null);
            boolean fainted = HealthPhases.ph(c, back.id, "health_fainted").equals("true");
            c.run(back::quit);
            c.sleep(1_000);
            var again = join(c);
            var after = show(c, again);
            c.check("EQ-quit-death", "기절 중 나가면 사망으로 1 닳는다", fainted && worn(after) == 1 && wearing(after, MASK, "9/10"),
                    "기절=" + fainted + " " + after);
        });
        return c.bots().getLast();
    }

    private static void beforeRestart(Ctx c, Bot p) {
        c.scenario("EQ-restart-set", REFS, () -> {
            c.clearInventory(p);
            choose(c, p, 3);
            hold(c, p, GLASSES, 1, "장비 착용", "착용했습니다");
            choose(c, p, 1);
            c.run(() -> p.player().closeInventory());
            c.run(() -> p.player().getInventory().setHelmet(Ctx.item(HAT, 1)));
            c.ticks(3);
            var shown = show(c, p);
            c.check("EQ-restart-set", "재시작 전: 마스크 9/10과 모자 10/10, 3번에 안경", kept(shown, 3).contains(GLASSES) && worn(shown) == 2 && wearing(shown, MASK, "9/10")
                    && wearing(shown, HAT, "10/10"), shown.toString());
        });
    }

    private static void afterRestart(Ctx c) {
        c.scenario("EQ-restart", REFS, () -> {
            var p = join(c);
            var shown = show(c, p);
            c.check("EQ-restart", "재시작해도 장비 두 개와 내구도, 효과가 그대로이고 소지품에 사본이 없다", worn(shown) == 2
                    && wearing(shown, MASK, "9/10") && wearing(shown, HAT, "10/10") && c.count(p, MASK) + c.count(p, HAT) == 0
                    && c.await(() -> max(c, p).equals("115"), T), shown + " 최대체력=" + max(c, p));
            choose(c, p, 3);
            var third = show(c, p);
            c.check("EQ-restart-preset", "재시작해도 3번에 보관한 안경이 남아 있어 갈아입는다", worn(third) == 1 && wearing(third, GLASSES, "10/10")
                    && kept(third, 1).contains(MASK) && kept(third, 1).contains(HAT), third.toString());
        });
    }
}
