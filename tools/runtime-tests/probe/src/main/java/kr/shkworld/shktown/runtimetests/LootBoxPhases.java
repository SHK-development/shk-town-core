package kr.shkworld.shktown.runtimetests;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.BlockFace;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/**
 * 생활 상자와 수련서 (life-box.md). 확률표는 단위 시험이 기획서와 대조하므로, 여기서는 나올 것을 하나로 정해 놓고 실제 서버에서
 * 소지품·소지금·경험치가 맞게 바뀌는지 본다.
 * <ul>
 *   <li>BOX-space: 가장 큰 묶음을 받을 빈칸이 없으면 상자가 그대로다.</li>
 *   <li>BOX-item·BOX-money: 물품과 현금은 가방에 들어가고 창에 하나만 보인다. 현금은 거래할 수 없고 한 번 우클릭하면 한 장만 소지금이 된다.</li>
 *   <li>BOX-manual: 라이센스가 없으면 수련서가 남고, 있으면 한 장으로 경험치가 오른다.</li>
 *   <li>BOX-locked: 배낭과 차키는 안내만 한다.</li>
 * </ul>
 */
final class LootBoxPhases {
    private static final String REFS = "life-box.md LIFEBOX-REQ-001~009";
    private static final String BOX = "shktown:mining_rare_box";
    private static final String SULFUR = "shktown:mining_sulfur";
    private static final String CASH = "shktown:loot_box_money";
    private static final String MANUAL = "shktown:mining_manual";

    private LootBoxPhases() {}

    static void run(Ctx c, Bot p) {
        c.scenario("BOX", REFS, () -> {
            var original = read(c);
            try {
                boxes(c, p, original);
            } finally {
                write(c, original);
            }
            refusedInChest(c, p);
            manual(c, p);
            locked(c, p);
            c.clearInventory(p);
        });
    }

    private static void boxes(Ctx c, Bot p, String original) {
        // 배포한 표 그대로: 유황 40개(20개씩 두 칸)를 받을 자리가 한 칸 모자라다
        hold(c, p, BOX, 2);
        fill(c, p, 2);
        use(c, p);
        c.check("BOX-space", REFS, c.count(p, BOX) == 2 && p.saw("가방에 자리가 없습니다"), "상자 " + c.count(p, BOX));

        write(c, only(original, "item: '" + SULFUR + "', amount: 40"));
        hold(c, p, BOX, 2);
        use(c, p);
        var title = c.main(() -> EquipmentPhases.titleNow(p));
        var shown = shown(c, p);
        c.run(() -> p.player().closeInventory());
        c.check("BOX-item", REFS, c.count(p, BOX) == 1 && c.count(p, SULFUR) == 40 && title.contains("에서 나온 물품") && shown.equals("1가지 x40"),
                "상자 " + c.count(p, BOX) + ", 유황 " + c.count(p, SULFUR) + ", 창 '" + title + "' " + shown);

        write(c, only(original, "money: 30000"));
        hold(c, p, BOX, 1);
        c.setBalance(p, 1_000);
        use(c, p);
        var money = shown(c, p);
        c.run(() -> p.player().closeInventory());
        c.ticks(3);
        long before = (long) c.balance(p);
        boolean bound = c.main(() -> {
            var cash = java.util.Arrays.stream(p.player().getInventory().getStorageContents())
                    .filter(item -> item != null && !item.isEmpty()).findFirst().orElse(null);
            // 같은 현금 두 장을 손에 든다: 한 번에 한 장만 없어져야 한다
            p.player().getInventory().clear();
            p.player().getInventory().setItem(0, cash == null ? null : cash.asQuantity(2));
            return cash != null && kr.shkworld.shktown.service.item.Untradable.is(cash);
        });
        c.ticks(20);
        use(c, p);
        long first = (long) c.balance(p);
        int left = c.count(p, CASH);
        use(c, p);
        use(c, p); // 손이 빈 뒤에는 아무 일도 없다
        c.check("BOX-money", REFS, before == 1_000 && bound && first == 31_000 && left == 1 && c.balance(p) == 61_000
                && c.count(p, BOX) == 0 && money.equals("1가지 x1 현금 30,000원") && empty(c, p),
                "열 때 소지금 " + before + ", 거래 불가 " + bound + ", 한 장 " + first + " (남은 현금 " + left + "), 두 장 " + c.balance(p)
                        + ", 상자 " + c.count(p, BOX) + ", 창 " + money + ", 가방 빔 " + empty(c, p));
    }

    /** 거래 불가 아이템을 상자에 넣으려 하면 막은 이유가 상자 제목 자리에 잠시 보이고 원래 이름으로 돌아온다. */
    private static void refusedInChest(Ctx c, Bot p) {
        c.clearInventory(p);
        // 실제 통을 놓고 연다: 빈 창으로 만든 통은 제목이 번역 이름이 아니라 "Barrel"이다
        var spot = c.main(() -> p.player().getLocation().add(0, 3, 0).getBlock());
        c.run(() -> {
            spot.setType(org.bukkit.Material.BARREL, false);
            p.player().getInventory().setItem(9, kr.shkworld.shktown.service.item.Untradable.mark(Ctx.item(SULFUR, 1)));
            p.player().openInventory(((org.bukkit.block.Barrel) spot.getState(false)).getInventory());
        });
        c.ticks(3);
        c.run(() -> Bukkit.getPluginManager().callEvent(new org.bukkit.event.inventory.InventoryClickEvent(p.player().getOpenInventory(),
                org.bukkit.event.inventory.InventoryType.SlotType.CONTAINER, 27, org.bukkit.event.inventory.ClickType.SHIFT_LEFT,
                org.bukkit.event.inventory.InventoryAction.MOVE_TO_OTHER_INVENTORY)));
        c.ticks(3);
        var told = shownTitle(c, p);
        boolean restored = c.await(() -> p.player().getOpenInventory().getTitle().equals("통"), 6_000);
        var after = shownTitle(c, p);
        c.run(() -> {
            p.player().closeInventory();
            spot.setType(org.bukkit.Material.AIR, false);
        });
        c.check("ITEM-refused-title", "창이 열려 있을 때의 안내는 창 안에", told.contains("넣을 수 없습니다") && restored,
                "막았을 때 '" + told + "', 끝난 뒤 '" + after + "'");
    }

    /** 열린 뒤에 바꾼 제목까지 본다 ({@code title()}은 열 때의 제목만 준다). */
    private static String shownTitle(Ctx c, Bot p) {
        return c.main(() -> org.bukkit.ChatColor.stripColor(p.player().getOpenInventory().getTitle()));
    }

    private static void manual(Ctx c, Bot p) {
        hold(c, p, MANUAL, 2);
        c.run(p::take);
        use(c, p);
        c.await(() -> p.saw("라이센스가 있어야"), 5_000);
        boolean kept = c.count(p, MANUAL) == 2 && p.saw("라이센스가 있어야");

        c.console("shklicense give " + p.name + " mining");
        c.await(() -> experience(c, p) == 0, 10_000);
        use(c, p);
        c.await(() -> experience(c, p) == 100, 10_000);
        c.check("BOX-manual", REFS, kept && experience(c, p) == 100 && c.count(p, MANUAL) == 1,
                "라이센스가 없을 때 남음 " + kept + ", 경험치 " + experience(c, p) + ", 남은 수련서 " + c.count(p, MANUAL));
    }

    private static void locked(Ctx c, Bot p) {
        var wrong = new StringBuilder();
        for (var item : new String[] {"shktown:mining_backpack", "shktown:mining_truck_key"}) {
            hold(c, p, item, 1);
            c.run(p::take);
            use(c, p);
            if (!p.saw("아직 사용할 수 없는") || c.count(p, item) != 1) {
                wrong.append(item).append(' ').append(p.messages).append(' ');
            }
        }
        c.check("BOX-locked", REFS, wrong.isEmpty(), "배낭과 차키 " + (wrong.isEmpty() ? "안내만 나옴" : wrong.toString()));
    }

    // ---------------------------------------------------------------- 도구

    private static long experience(Ctx c, Bot p) {
        long rows = c.coreScalar("SELECT COUNT(*) FROM life_license_progress WHERE player_uuid = ? AND license_id = 'mining'", p.id.toString());
        return rows == 0 ? -1 : c.coreScalar("SELECT experience FROM life_license_progress WHERE player_uuid = ? AND license_id = 'mining'",
                p.id.toString());
    }

    private static void hold(Ctx c, Bot p, String item, int amount) {
        c.clearInventory(p);
        c.run(() -> {
            p.player().getInventory().setHeldItemSlot(0);
            p.player().getInventory().setItem(0, Ctx.item(item, amount));
        });
        c.ticks(20); // 바로 앞에서 상자를 연 직후의 막음이 풀릴 때까지
    }

    private static void fill(Ctx c, Bot p, int from) {
        c.run(() -> {
            for (int slot = from; slot < 36; slot++) {
                p.player().getInventory().setItem(slot, new ItemStack(Material.STONE, 64));
            }
        });
    }

    private static void use(Ctx c, Bot p) {
        c.run(() -> Bukkit.getPluginManager().callEvent(new PlayerInteractEvent(p.player(), Action.RIGHT_CLICK_AIR,
                p.player().getInventory().getItem(0), null, BlockFace.SELF, EquipmentSlot.HAND)));
        c.ticks(3);
    }

    private static boolean empty(Ctx c, Bot p) {
        return c.main(() -> p.player().getInventory().isEmpty());
    }

    /** 돌림판이 멈춘 뒤 창에 보이는 것: 가짓수, 수량, 돈이면 금액. */
    private static String shown(Ctx c, Bot p) {
        c.await(() -> p.player().getOpenInventory().getTopInventory().getItem(10) == null, 6_000);
        return c.main(() -> {
            int kinds = 0;
            ItemStack last = null;
            for (var item : p.player().getOpenInventory().getTopInventory().getContents()) {
                if (item != null && !item.isEmpty()) {
                    kinds++;
                    last = item;
                }
            }
            if (last == null) {
                return "비어 있음";
            }
            var name = last.getItemMeta().hasDisplayName() ? net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
                    .plainText().serialize(last.getItemMeta().displayName()) : "";
            return kinds + "가지 x" + last.getAmount() + (name.endsWith("원") ? " " + name : "");
        });
    }

    /** 채광 희귀 상자에서 한 가지만 나오게 한다. */
    private static String only(String original, String row) {
        return original.replaceAll("(?ms)^  '?" + BOX + "'?:.*?(?=^  \\S|^\\S)", "  '" + BOX + "':\n    items:\n      - {" + row + ", percent: 100}\n");
    }

    private static java.nio.file.Path file(Ctx c) {
        return c.main(() -> Bukkit.getPluginManager().getPlugin("SHKTown").getDataFolder().toPath().resolve("loot-boxes.yml"));
    }

    private static String read(Ctx c) {
        try {
            return Files.readString(file(c), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void write(Ctx c, String text) {
        try {
            Files.writeString(file(c), text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        c.console("shktown reload loot-boxes " + Ctx.ADMIN_REASON);
        c.ticks(10);
    }
}
