package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.EquipmentPhases.HAT;
import static kr.shkworld.shktown.runtimetests.EquipmentPhases.click;
import static kr.shkworld.shktown.runtimetests.EquipmentPhases.hold;
import static kr.shkworld.shktown.runtimetests.EquipmentPhases.max;
import static kr.shkworld.shktown.runtimetests.EquipmentPhases.titleNow;
import static kr.shkworld.shktown.runtimetests.Phases.T;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

/**
 * 인첸트와 개조 (core/enchant-mod.md): 서적과 꾸러미 열기, 마법부여, 개조, 창에 올려 둔 물건의 보존, 새 효과, 전투 중 장비창.
 * 성공률과 감소 확률은 enchant-mod.yml을 고쳐 다시 읽어 정해진 결과가 나오게 한다.
 */
final class EnchantPhases {
    private static final String REFS = "enchant-mod.md";
    private static final String BOOK = "shktown:enchant_book";
    private static final String SCROLL = "shktown:mod_scroll";
    private static final String BOOSTER = "shktown:mod_booster";
    private static final String TICKET = "shktown:durability_protection";
    private static final String DAGGER = "shktown:crafting_dagger";
    private static final String PICKAXE = "shktown:mining_pickaxe_basic";
    /** 새 효과를 모두 가진 허리띠 (run.ps1). */
    private static final String BELT = "shktown:log_b";
    /** 공무직 전용 장비. */
    private static final String POLICE = "shktown:police_uniform_head";
    /** 악세사리. */
    private static final String GLASSES = "shktown:log_e";

    // 마법부여 창(27칸)과 개조 창(45칸)의 칸
    private static final int E_GEAR = 10;
    private static final int E_RESULT = 14;
    private static final int E_START = 16;
    private static final int M_SCROLL = 10;
    private static final int M_START = 16;
    private static final int M_YES = 23;
    private static final int M_NO = 25;
    private static final int M_LESS = 28;
    private static final int M_BOOSTER = 29;

    private EnchantPhases() {}

    /** 마지막에 접속해 있는 유저를 돌려준다. */
    static Bot run(Ctx c, Bot p) {
        open(c, p);
        LootBoxPhases.run(c, p);
        enchant(c, p);
        var back = crash(c, p);
        mod(c, back);
        calm(c, back); // 뒤의 시험은 오래 걸려 몬스터에게 쓰러지면 창이 닫힌다
        held(c, back);
        dagger(c, back);
        effects(c, back);
        combat(c, back);
        config(c, 30, 25);
        return back;
    }

    // ---------------------------------------------------------------- 도구

    private static NamespacedKey key(String name) {
        return new NamespacedKey("shktown", name);
    }

    private static ItemStack marked(String item, String option, String target, int grade, int left) {
        var stack = Ctx.item(item, 1);
        stack.editMeta(meta -> {
            var data = meta.getPersistentDataContainer();
            data.set(key("scroll_uid"), PersistentDataType.STRING, UUID.randomUUID().toString());
            data.set(key("scroll_option"), PersistentDataType.STRING, option);
            data.set(key("scroll_target"), PersistentDataType.STRING, target);
            if (grade > 0) {
                data.set(key("scroll_grade"), PersistentDataType.INTEGER, grade);
            } else {
                data.set(key("scroll_left"), PersistentDataType.INTEGER, left);
            }
        });
        return stack;
    }

    private static ItemStack book(String enchant, int grade, String category) {
        return marked(BOOK, enchant, category, grade, 0);
    }

    private static ItemStack scroll(String mod, String slot, int left) {
        return marked(SCROLL, mod, slot, 0, left);
    }

    /** 개조의 성공률과, 실패했을 때 최대 내구도가 줄어들 확률을 정한다. 촉진제는 원래 값대로 더해진다. */
    private static void config(Ctx c, int success, int wear) {
        var file = c.main(() -> Bukkit.getPluginManager().getPlugin("SHKTown").getDataFolder().toPath().resolve("enchant-mod.yml"));
        try {
            var text = Files.readString(file, StandardCharsets.UTF_8)
                    .replaceAll("(?m)^  success-rate: .*$", "  success-rate: " + success)
                    .replaceAll("(?m)^  wear-rate: .*$", "  wear-rate: " + wear);
            Files.writeString(file, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        c.console("shktown reload enchant-mod " + Ctx.ADMIN_REASON);
        c.ticks(10);
    }

    private static void put(Ctx c, Bot p, int slot, ItemStack item) {
        c.run(() -> p.player().getInventory().setItem(slot, item));
    }

    private static ItemStack at(Ctx c, Bot p, int slot) {
        return c.main(() -> {
            var item = p.player().getInventory().getItem(slot);
            return item == null ? ItemStack.empty() : item.clone();
        });
    }

    /** 열린 창의 윗칸. */
    private static ItemStack top(Ctx c, Bot p, int slot) {
        return c.main(() -> {
            var view = p.player().getOpenInventory().getTopInventory();
            var item = slot < view.getSize() ? view.getItem(slot) : null;
            return item == null ? ItemStack.empty() : item.clone();
        });
    }

    private static String plain(net.kyori.adventure.text.Component text) {
        return text == null ? "" : PlainTextComponentSerializer.plainText().serialize(text);
    }

    private static String describe(ItemStack item) {
        if (item.isEmpty()) {
            return "(없음)";
        }
        var lore = item.lore() == null ? List.<net.kyori.adventure.text.Component>of() : item.lore();
        return plain(item.effectiveName()) + " | " + lore.stream().map(EnchantPhases::plain)
                .collect(java.util.stream.Collectors.joining(" | "));
    }

    /** 가방에서 처음 찾은 이 아이템. */
    private static ItemStack find(Ctx c, Bot p, String id) {
        return c.main(() -> {
            for (var item : p.player().getInventory().getStorageContents()) {
                if (item != null && !item.isEmpty() && Ctx.is(item, id)) {
                    return item.clone();
                }
            }
            return ItemStack.empty();
        });
    }

    private static String title(Ctx c, Bot p) {
        return c.main(() -> titleNow(p));
    }

    private static void press(Ctx c, Bot p, int raw) {
        click(c, p, raw, ClickType.LEFT);
        c.ticks(3);
    }

    /** 가방 칸(9~35)을 누른다. */
    private static void pressBag(Ctx c, Bot p, int size, int slot) {
        press(c, p, size + slot - 9);
    }

    private static void close(Ctx c, Bot p) {
        c.run(() -> p.player().closeInventory());
        c.ticks(3);
    }

    private static void npc(Ctx c, Bot p, String menu) {
        c.console("shknpc " + p.name + " " + menu);
        c.ticks(3);
    }

    /** 블록을 보며 한 번 누른 것처럼 같은 틱에 두 번 신호를 보낸다. */
    private static void rightClickTwice(Ctx c, Bot p) {
        c.run(() -> {
            signal(p);
            signal(p);
        });
        c.ticks(3);
    }

    private static void rightClick(Ctx c, Bot p) {
        c.run(() -> signal(p));
        c.ticks(3);
    }

    private static void signal(Bot p) {
            var inventory = p.player().getInventory();
            inventory.setHeldItemSlot(0);
            Bukkit.getPluginManager().callEvent(new org.bukkit.event.player.PlayerInteractEvent(p.player(),
                    org.bukkit.event.block.Action.RIGHT_CLICK_AIR, inventory.getItem(0), null, org.bukkit.block.BlockFace.SELF,
                    org.bukkit.inventory.EquipmentSlot.HAND));
    }

    private static void stones(Ctx c, Bot p, int from) {
        c.run(() -> {
            for (int slot = from; slot < 36; slot++) {
                var item = p.player().getInventory().getItem(slot);
                if (item == null || item.isEmpty()) {
                    p.player().getInventory().setItem(slot, new ItemStack(Material.STONE, 64));
                }
            }
        });
    }

    private static long treasury(Ctx c) {
        return c.coreScalar("SELECT COALESCE(SUM(delta), 0) FROM treasury_entries WHERE account_id = 'treasury'");
    }

    private static boolean trayed(Ctx c, Bot p) {
        return c.main(() -> p.player().getPersistentDataContainer().has(key("equipment_tray")));
    }

    // ---------------------------------------------------------------- 서적, 꾸러미, 상자, 시험용 옷

    private static void open(Ctx c, Bot p) {
        c.scenario("EN-open", REFS, () -> {
            c.clearInventory(p);
            put(c, p, 0, Ctx.item("shktown:enchant_book_1", 3));
            stones(c, p, 1);
            rightClick(c, p);
            c.check("EN-open-full", "빈칸이 없으면 서적을 열지 않고 줄지도 않는다", c.count(p, "shktown:enchant_book_1") == 3
                    && c.count(p, BOOK) == 0 && p.saw("인벤토리에 빈칸이 필요합니다."), describe(at(c, p, 0)));
            c.clearInventory(p);
            put(c, p, 0, Ctx.item("shktown:enchant_book_1", 3));
            rightClick(c, p);
            rightClick(c, p);
            rightClick(c, p);
            var opened = describe(find(c, p, BOOK));
            c.check("EN-open-book", "서적 3권을 열면 개봉한 서적이 겹치지 않고 3칸에 생기며 이름에 분류와 등급이 있다",
                    c.count(p, "shktown:enchant_book_1") == 0 && slots(c, p, BOOK) == 3 && opened.matches("\\[(의류|악세사리)] .+ (I|II|III|IV) \\|.*"),
                    opened + " 칸=" + slots(c, p, BOOK));
            c.clearInventory(p);
            put(c, p, 0, Ctx.item("shktown:mod_pack_2", 2));
            rightClick(c, p);
            rightClick(c, p);
            boolean apart = slots(c, p, SCROLL) == 2 && c.count(p, SCROLL) == 2;
            c.clearInventory(p);
            put(c, p, 0, Ctx.item("shktown:mod_pack_2", 1));
            rightClickTwice(c, p);
            c.check("EN-open-last", "마지막 꾸러미를 열 때 신호가 두 번 와도 개조서 1장만 생기고 개조 창이 바로 열리지 않는다", apart && c.count(p, SCROLL) == 1
                    && !title(c, p).contains("개조"), "개조서=" + c.count(p, SCROLL) + " 제목=" + title(c, p));
            c.clearInventory(p);
            put(c, p, 0, Ctx.item("shktown:mod_pack_2", 2));
            rightClick(c, p);
            rightClick(c, p);
            c.check("EN-open-pack", "꾸러미 2개를 열면 개조서가 겹치지 않고 2칸에 생기며 이름에 부위가, 설명에 남은 횟수가 있고 성공률은 없다", slots(c, p, SCROLL) == 2 && c.count(p, SCROLL) == 2
                            && describe(find(c, p, SCROLL)).matches("\\[[^]]+] .+ 개조서 \\|.*남은 횟수 3 / 3"),
                    describe(find(c, p, SCROLL)));
            c.clearInventory(p);
            var one = scroll("p1_mine_01", "top", 3);
            var two = scroll("p1_mine_01", "top", 3);
            c.run(() -> p.player().getInventory().addItem(one, two));
            c.check("EN-scroll-apart", "수식어, 부위, 남은 횟수가 같은 개조서 두 장도 합쳐지지 않는다", slots(c, p, SCROLL) == 2,
                    "칸=" + slots(c, p, SCROLL));

            c.clearInventory(p);
            c.run(() -> p.player().performCommand("시험옷"));
            c.ticks(3);
            boolean refused = !title(c, p).contains("시험용 옷");
            npc(c, p, "시험옷");
            c.command(p, "작업대 시작", null, 300);
            c.ticks(5);
            var noticed = c.main(() -> p.player().getOpenInventory().getTitle());
            boolean pictured = noticed.contains("<image:shktown:gui/test_wear>") && noticed.contains("작업대가 없습니다");
            press(c, p, 22);
            close(c, p);
            int wear = c.count(p, "shktown:test_wear_top");
            int kinds = c.main(() -> (int) java.util.Arrays.stream(p.player().getInventory().getStorageContents())
                    .filter(item -> item != null && !item.isEmpty()).count());
            c.check("EN-test-wear", "시험용 옷은 NPC로만 열리고 모두 받기로 9종이 들어온다. 안내가 와도 배경 그림이 남는다",
                    refused && wear == 1 && kinds == 9 && pictured, "직접=" + !refused + " 종류=" + kinds + " 안내 제목=" + noticed);
            c.clearInventory(p);
        });
    }

    private static int slots(Ctx c, Bot p, String id) {
        return c.main(() -> (int) java.util.Arrays.stream(p.player().getInventory().getStorageContents())
                .filter(item -> item != null && !item.isEmpty() && Ctx.is(item, id)).count());
    }

    // ---------------------------------------------------------------- 마법부여

    private static void enchant(Ctx c, Bot p) {
        c.scenario("EN-enchant", REFS, () -> {
            c.clearInventory(p);
            c.setBalance(p, 100);
            c.run(() -> p.player().performCommand("마법부여장"));
            c.ticks(3);
            boolean refused = !title(c, p).contains("마법부여");
            put(c, p, 9, Ctx.item(HAT, 2));
            put(c, p, 10, book("health", 4, "CLOTHING"));
            npc(c, p, "마법부여장");
            pressBag(c, p, 27, 9);
            pressBag(c, p, 27, 10);
            var preview = describe(top(c, p, E_RESULT));
            c.check("EN-preview", "장비 1개와 서적을 올리면 결과 칸에 등급, 범위, 비용이 보인다. 명령으로는 열리지 않는다", refused && c.count(p, HAT) == 1
                    && c.count(p, BOOK) == 0 && preview.contains("체력 IV") && preview.contains("최대 체력 +6~8 HP")
                    && preview.contains("100,000원"), preview);
            press(c, p, E_RESULT);
            c.check("EN-poor", "돈이 모자라면 시작하지 않는다", title(c, p).contains("돈이 부족합니다") && c.balance(p) == 100, title(c, p));

            c.setBalance(p, 150_000);
            long before = treasury(c);
            press(c, p, E_START);
            c.sleep(1_000);
            boolean working = title(c, p).contains("마법부여 중");
            close(c, p);
            c.sleep(3_500);
            c.check("EN-cancel", "끝나기 전에 닫으면 장비와 서적이 돌아오고 비용도 없다", working && c.count(p, HAT) == 2 && c.count(p, BOOK) == 1
                    && c.balance(p) == 150_000 && !trayed(c, p) && !describe(find(c, p, HAT)).contains("| 최대 체력 +"),
                    "진행=" + working + " 창에 남음=" + trayed(c, p) + " 잔액=" + c.balance(p) + " 모자=" + c.count(p, HAT) + " 서적=" + c.count(p, BOOK)
                            + " " + describe(find(c, p, HAT)));

            c.clearInventory(p);
            put(c, p, 9, Ctx.item(HAT, 1));
            put(c, p, 10, book("health", 4, "CLOTHING"));
            npc(c, p, "마법부여장");
            pressBag(c, p, 27, 9);
            pressBag(c, p, 27, 10);
            press(c, p, E_RESULT);
            boolean done = c.await(() -> titleNow(p).contains("마법부여 완료"), 15_000);
            boolean paid = c.await(() -> c.balance(p) == 50_000 && treasury(c) - before == 50_000, 5_000);
            boolean waiting = c.count(p, HAT) == 0;
            press(c, p, E_RESULT);
            var made = describe(find(c, p, HAT));
            c.check("EN-enchant", "3초 뒤 성공하고 100,000원이 빠지며 절반이 국고로 간다. 결과를 누르면 가방으로 오고 서적은 사라진다", done && paid
                    && waiting && c.count(p, HAT) == 1 && c.count(p, BOOK) == 0 && made.matches(".*최대 체력 \\+[678] HP.*"),
                    made + " 잔액=" + c.balance(p) + " 국고+" + (treasury(c) - before));

            var enchanted = find(c, p, HAT);
            c.clearInventory(p);
            put(c, p, 9, enchanted);
            put(c, p, 10, book("health", 1, "CLOTHING"));
            npc(c, p, "마법부여장");
            pressBag(c, p, 27, 9);
            var twice = title(c, p);
            close(c, p);
            put(c, p, 11, Ctx.item(GLASSES, 1));
            npc(c, p, "마법부여장");
            pressBag(c, p, 27, 10);
            pressBag(c, p, 27, 11);
            var wrong = title(c, p);
            close(c, p);
            put(c, p, 12, Ctx.item(POLICE, 1));
            npc(c, p, "마법부여장");
            pressBag(c, p, 27, 12);
            var police = title(c, p);
            close(c, p);
            c.check("EN-refuse", "이미 인첸트가 있거나 분류가 다르거나 경찰 장비면 올리지 않고 이유를 제목에 보인다",
                    twice.contains("기존 인첸트를 먼저 제거해 주세요.") && wrong.contains("의류") && police.contains("이 장비에는 쓸 수 없습니다")
                            && c.count(p, HAT) == 1 && c.count(p, GLASSES) == 1 && c.count(p, POLICE) == 1 && c.count(p, BOOK) == 1,
                    twice + " / " + wrong + " / " + police);

            // 돌려받을 자리가 없으면 선물함으로 간다
            c.clearInventory(p);
            put(c, p, 9, Ctx.item(HAT, 1));
            put(c, p, 10, book("health", 1, "CLOTHING"));
            npc(c, p, "마법부여장");
            pressBag(c, p, 27, 9);
            pressBag(c, p, 27, 10);
            stones(c, p, 0);
            close(c, p);
            int carried = c.count(p, HAT) + c.count(p, BOOK);
            c.clearInventory(p);
            c.command(p, "선물함 모두받기", "받았", T);
            c.check("EN-full-bag", "가방이 가득 찬 채 닫으면 올린 것이 선물함에 한 번씩 있다", carried == 0 && c.count(p, HAT) == 1
                    && c.count(p, BOOK) == 1 && !trayed(c, p), "닫은 뒤 가방=" + carried + " 받은 뒤=" + c.count(p, HAT) + "," + c.count(p, BOOK));

            // 창을 연 채 사망
            c.clearInventory(p);
            put(c, p, 9, Ctx.item(HAT, 1));
            put(c, p, 10, book("health", 1, "CLOTHING"));
            npc(c, p, "마법부여장");
            pressBag(c, p, 27, 9);
            pressBag(c, p, 27, 10);
            EquipmentPhases.die(c, p);
            close(c, p);
            c.check("EN-death", "창을 연 채 사망해도 장비와 서적이 한 번씩 남는다", c.count(p, HAT) == 1 && c.count(p, BOOK) == 1 && !trayed(c, p),
                    "모자=" + c.count(p, HAT) + " 서적=" + c.count(p, BOOK));
            c.clearInventory(p);
        });
    }

    /** 체력 인첸트가 붙은 새 모자 (최대 체력 줄이 기본 효과까지 두 줄이다). */
    static ItemStack enchanted(Ctx c, Bot p) {
        c.clearInventory(p);
        c.setBalance(p, 10_000);
        put(c, p, 9, Ctx.item(HAT, 1));
        put(c, p, 10, book("health", 1, "CLOTHING"));
        npc(c, p, "마법부여장");
        pressBag(c, p, 27, 9);
        pressBag(c, p, 27, 10);
        press(c, p, E_RESULT);
        c.await(() -> titleNow(p).contains("마법부여 완료"), 15_000);
        close(c, p);
        return find(c, p, HAT);
    }

    private static ItemStack first(Bot p, String id) {
        for (var item : p.player().getInventory().getStorageContents()) {
            if (item != null && !item.isEmpty() && Ctx.is(item, id)) {
                return item.clone();
            }
        }
        throw new IllegalStateException("가방에 없음: " + id);
    }

    // ---------------------------------------------------------------- 갑자기 꺼진 서버

    /** 유저 파일. 서버가 갑자기 꺼지면 마지막으로 저장된 이 파일로 다시 접속한다. */
    private static Path data(Ctx c, UUID id) {
        try (var files = Files.walk(c.root(), 6)) {
            return files.filter(file -> file.getFileName().toString().equals(id + ".dat")).findFirst().orElseThrow();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 지금 저장된 파일로 서버가 꺼졌다 켜진 것처럼 다시 접속한다. */
    private static Bot revert(Ctx c, Bot p, Path file, Path copy) {
        c.run(p::quit);
        c.sleep(1_000);
        try {
            Files.copy(copy, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        var back = EquipmentPhases.join(c, p.name);
        c.ticks(10);
        return back;
    }

    private static Path copy(Path file) {
        var copy = file.resolveSibling(file.getFileName() + ".rt");
        try {
            return Files.copy(file, copy, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Bot crash(Ctx c, Bot start) {
        var last = new Bot[] {start};
        c.scenario("EN-crash", REFS, () -> {
            var p = start;
            c.clearInventory(p);
            put(c, p, 9, Ctx.item(HAT, 1));
            put(c, p, 10, book("health", 1, "CLOTHING"));
            npc(c, p, "마법부여장");
            pressBag(c, p, 27, 9);
            pressBag(c, p, 27, 10);
            c.run(p.player()::saveData);
            var file = data(c, p.id);
            var saved = copy(file);
            p = revert(c, p, file, saved);
            last[0] = p;
            boolean once = c.count(p, HAT) == 1 && c.count(p, BOOK) == 1 && !trayed(c, p);
            c.run(p::quit);
            c.sleep(500);
            p = EquipmentPhases.join(c, p.name);
            last[0] = p;
            c.ticks(10);
            c.check("EN-crash-placed", "물건을 올려 둔 채 서버가 꺼져도 다시 접속하면 한 번만 돌아오고, 또 접속해도 늘지 않는다", once
                    && c.count(p, HAT) == 1 && c.count(p, BOOK) == 1, "처음=" + once + " 다음=" + c.count(p, HAT) + "," + c.count(p, BOOK));

            c.clearInventory(p);
            c.setBalance(p, 50_000);
            put(c, p, 9, Ctx.item(HAT, 1));
            put(c, p, 10, book("health", 1, "CLOTHING"));
            c.run(p.player()::saveData);
            npc(c, p, "마법부여장");
            pressBag(c, p, 27, 9);
            pressBag(c, p, 27, 10);
            press(c, p, E_RESULT);
            var owner = p;
            boolean done = c.await(() -> titleNow(owner).contains("마법부여 완료"), 15_000);
            saved = copy(file); // 결과를 가방으로 받기 전에 꺼졌다
            p = revert(c, p, file, saved);
            last[0] = p;
            var made = describe(find(c, p, HAT));
            c.check("EN-crash-done", "마법부여가 끝난 직후 꺼져도 붙은 장비가 하나 돌아오고 서적은 되살아나지 않으며 비용도 한 번이다", done
                    && c.count(p, HAT) == 1 && c.count(p, BOOK) == 0 && made.contains("| 최대 체력 +") && c.balance(p) == 40_000,
                    made + " 서적=" + c.count(p, BOOK) + " 잔액=" + c.balance(p));

            // 개조 한 번을 실패한 직후 꺼진다
            config(c, 0, 0);
            c.clearInventory(p);
            put(c, p, 0, scroll("p1_mine_01", "top", 3));
            put(c, p, 9, Ctx.item(EquipmentPhases.SHIRT, 1));
            put(c, p, 10, Ctx.item(BOOSTER, 5));
            rightClick(c, p);
            press(c, p, M_BOOSTER); // 촉진제를 빼면 성공률이 0%다
            pressBag(c, p, 45, 9);
            press(c, p, M_START);
            var trying = p;
            boolean failed = c.await(() -> titleNow(trying).contains("실패"), 10_000);
            saved = copy(file);
            p = revert(c, p, file, saved);
            last[0] = p;
            var paper = describe(find(c, p, SCROLL));
            c.check("EN-crash-mod", "개조 시도 직후 꺼져도 장비, 개조서(남은 2회), 촉진제가 한 번씩 돌아온다", failed && c.count(p, EquipmentPhases.SHIRT) == 1
                    && c.count(p, SCROLL) == 1 && paper.contains("2 / 3") && c.count(p, BOOSTER) == 5, paper + " 촉진제=" + c.count(p, BOOSTER));
            c.clearInventory(p);
        });
        return last[0];
    }

    // ---------------------------------------------------------------- 개조

    private static void mod(Ctx c, Bot p) {
        c.scenario("EN-mod-empty", REFS, () -> {
            c.clearInventory(p);
            put(c, p, 0, scroll("p1_mine_01", "top", 3));
            rightClick(c, p);
            click(c, p, 30, ClickType.LEFT);
            c.ticks(3);
            var none = title(c, p);
            int placed = c.count(p, SCROLL);
            press(c, p, M_SCROLL);
            int back = c.count(p, SCROLL);
            close(c, p);
            c.check("EN-mod-empty", "촉진제가 없으면 늘리기가 이유를 알리고, 올린 개조서를 누르면 가방으로 돌아온다",
                    none.contains("가방에 촉진제가 없습니다") && placed == 0 && back == 1 && c.count(p, SCROLL) == 1,
                    "제목=" + none + " 올린 뒤 가방 개조서=" + placed + " 뺀 뒤=" + back);
        });

        c.scenario("EN-mod", REFS, () -> {
            config(c, 100, 0);
            c.clearInventory(p);
            put(c, p, 0, scroll("p1_mine_01", "top", 3));
            put(c, p, 9, Ctx.item(EquipmentPhases.SHIRT, 1));
            put(c, p, 10, Ctx.item(BOOSTER, 25));
            put(c, p, 11, Ctx.item(BOOSTER, 25));
            rightClick(c, p);
            int gathered = top(c, p, M_BOOSTER).getAmount();
            int left = c.count(p, BOOSTER);
            press(c, p, M_LESS);
            int less = top(c, p, M_BOOSTER).getAmount();
            var titles = new java.util.ArrayList<>(List.of(title(c, p)));
            for (int i = 0; i < 2; i++) { // 두 번째는 이미 한도다
                click(c, p, 30, ClickType.LEFT);
                c.ticks(3);
                titles.add(title(c, p));
            }
            c.check("EN-boosters", "촉진제를 두 묶음에서 40개까지 모아 올리고, 단추로 하나씩 줄이고 늘린다", gathered == 40 && left == 10 && less == 39
                    && top(c, p, M_BOOSTER).getAmount() == 40 && c.count(p, BOOSTER) == 10
                    && titles.get(0).contains("촉진제 39개") && titles.get(1).contains("촉진제 40개") && titles.get(2).contains("40개까지"),
                    "올린 수=" + gathered + " 남은 수=" + left + " 줄인 뒤=" + less + " 제목=" + titles);
            pressBag(c, p, 45, 9);
            press(c, p, M_START);
            c.sleep(1_000);
            close(c, p);
            c.sleep(3_000);
            var untouched = describe(find(c, p, SCROLL));
            c.check("EN-mod-cancel", "진행 중에 닫으면 그 시도만 취소되고 횟수와 촉진제가 그대로다", c.count(p, BOOSTER) == 50 && c.count(p, EquipmentPhases.SHIRT) == 1
                    && c.count(p, SCROLL) == 1 && !untouched.contains("2 / 3"), untouched + " 촉진제=" + c.count(p, BOOSTER));

            c.clearInventory(p);
            put(c, p, 0, scroll("p1_mine_01", "top", 3));
            put(c, p, 9, Ctx.item(EquipmentPhases.SHIRT, 1));
            put(c, p, 10, Ctx.item(BOOSTER, 99));
            var original = describe(at(c, p, 9)).split(" \\| ")[0];
            rightClick(c, p);
            pressBag(c, p, 45, 9);
            press(c, p, M_START);
            boolean success = c.await(() -> titleNow(p).contains("개조 성공"), 10_000);
            close(c, p);
            var first = describe(find(c, p, EquipmentPhases.SHIRT));
            c.check("EN-mod-success", "성공하면 99개 묶음에서 40개만 쓰고 개조서가 사라지며 이름 앞에 수식어가 붙는다", success
                    && c.count(p, BOOSTER) == 59 && c.count(p, SCROLL) == 0 && first.startsWith("뾰족한 " + original)
                    && first.contains("채광 작업시간"), first + " 촉진제=" + c.count(p, BOOSTER));

            c.run(() -> {
                var gear = first(p, EquipmentPhases.SHIRT);
                p.player().getInventory().clear();
                p.player().getInventory().setItem(9, gear);
            });
            put(c, p, 0, scroll("p1_mine_04", "top", 3));
            var paper = scroll("p1_mine_04", "top", 3);
            put(c, p, 10, paper);
            rightClick(c, p);
            pressBag(c, p, 45, 9);
            press(c, p, M_START);
            var asked = title(c, p);
            var sentence = describe(top(c, p, M_START));
            press(c, p, M_START); // 두 번 눌러도 시작하지 않는다
            press(c, p, 12); // 올린 장비도 빠지지 않는다
            var still = title(c, p);
            press(c, p, M_NO);
            var refused = title(c, p);
            press(c, p, M_START);
            close(c, p); // 묻는 중에 닫는다
            c.sleep(3_500);
            var kept = describe(find(c, p, EquipmentPhases.SHIRT));
            c.check("EN-mod-confirm", "이미 개조한 장비는 시작하기 전에 묻고, 취소하거나 창을 닫으면 장비와 개조서가 그대로 남는다",
                    asked.contains("기존 개조가 사라집니다") && sentence.contains("개조에 성공하면 | 기존 개조 효과가 사라집니다. | 계속하시겠습니까?") && still.equals(asked)
                            && !refused.contains("사라집니다") && kept.startsWith("뾰족한 " + original) && c.count(p, EquipmentPhases.SHIRT) == 1
                            && c.count(p, SCROLL) == 2, asked + " / " + sentence + " / " + refused + " / " + kept + " 개조서=" + c.count(p, SCROLL));
            c.run(() -> {
                var gear = first(p, EquipmentPhases.SHIRT);
                p.player().getInventory().clear();
                p.player().getInventory().setItem(9, gear);
                p.player().getInventory().setItem(0, paper);
            });
            rightClick(c, p);
            pressBag(c, p, 45, 9);
            press(c, p, M_START);
            press(c, p, M_YES);
            c.await(() -> titleNow(p).contains("개조 성공"), 10_000);
            close(c, p);
            var second = describe(find(c, p, EquipmentPhases.SHIRT));
            c.check("EN-mod-replace", "다시 개조하면 효과와 수식어가 바뀌고 전의 것은 남지 않는다", second.startsWith("은은한 " + original)
                    && !second.contains("뾰족한") && !second.contains("작업시간") && second.contains("채광 2배"), second);

            // 촉진제 없이 성공률 0%, 감소 확률 100%
            config(c, 0, 100);
            c.clearInventory(p);
            put(c, p, 0, scroll("p1_mine_01", "top", 3));
            put(c, p, 9, Ctx.item(EquipmentPhases.SHIRT, 1));
            put(c, p, 10, Ctx.item(TICKET, 2));
            rightClick(c, p);
            pressBag(c, p, 45, 9);
            pressBag(c, p, 45, 10);
            press(c, p, M_START);
            c.await(() -> titleNow(p).contains("보호권 1장"), 10_000);
            var saved = title(c, p);
            press(c, p, 33); // 남은 보호권을 돌려받는다
            int tickets = c.count(p, TICKET);
            press(c, p, M_START);
            c.await(() -> titleNow(p).contains("최대 내구도가 1"), 10_000);
            var worn = title(c, p);
            press(c, p, M_START);
            c.await(() -> titleNow(p).contains("마지막 실패"), 10_000);
            var spent = title(c, p);
            close(c, p);
            var tired = describe(find(c, p, EquipmentPhases.SHIRT));
            c.check("EN-mod-fail", "실패하면 보호권이 감소를 막고 1장만 줄고, 보호권이 없으면 최대 내구도가 1씩 준다. 3번 실패하면 개조서가 사라진다",
                    saved.contains("보호권 1장") && tickets == 1 && worn.contains("1 줄었습니다") && spent.contains("내구도 1 감소") && tired.contains("8 / 8")
                            && c.count(p, SCROLL) == 0 && c.count(p, TICKET) == 1, saved + " / " + worn + " / " + spent + " / " + tired);

            c.clearInventory(p);
            hold(c, p, EquipmentPhases.SHIRT, 1, "shkequip durability " + p.name + " 1 1 " + Ctx.ADMIN_REASON, "바꿨습니다");
            c.run(() -> {
                p.player().getInventory().setItem(9, p.player().getInventory().getItem(0));
                p.player().getInventory().setItem(0, null);
            });
            put(c, p, 0, scroll("p1_mine_01", "top", 3));
            rightClick(c, p);
            pressBag(c, p, 45, 9);
            press(c, p, M_START);
            c.await(() -> titleNow(p).contains("부서져"), 10_000);
            var broke = title(c, p);
            close(c, p);
            var ruin = describe(find(c, p, EquipmentPhases.SHIRT));
            c.check("EN-mod-break", "1/1 장비는 0/0으로 파괴되어 돌아오고 개조서도 사라지며 되살릴 수 없다고 보인다", broke.contains("부서져")
                    && ruin.contains("(파괴됨)") && ruin.contains("0 / 0") && c.count(p, SCROLL) == 0 && c.count(p, EquipmentPhases.SHIRT) == 1, broke + " / " + ruin);

            c.clearInventory(p);
            put(c, p, 0, scroll("p1_mine_01", "feet", 3));
            put(c, p, 9, Ctx.item(EquipmentPhases.SHIRT, 1));
            put(c, p, 10, Ctx.item(GLASSES, 1));
            put(c, p, 11, Ctx.item(POLICE, 1));
            put(c, p, 12, Ctx.item("shktown:recycling_battery", 1));
            rightClick(c, p);
            pressBag(c, p, 45, 12);
            var other = title(c, p);
            pressBag(c, p, 45, 9);
            var part = title(c, p);
            pressBag(c, p, 45, 10);
            var accessory = title(c, p);
            pressBag(c, p, 45, 11);
            var police = title(c, p);
            close(c, p);
            c.check("EN-mod-refuse", "부위가 다른 장비, 악세사리, 경찰 장비, 장비가 아닌 물건은 올라가지 않고 이유가 보인다", other.contains("올릴 수 없습니다") && part.contains("만 넣을 수 있습니다")
                    && accessory.contains("쓸 수 없습니다") && police.contains("쓸 수 없습니다") && c.count(p, EquipmentPhases.SHIRT) == 1 && c.count(p, GLASSES) == 1
                    && c.count(p, POLICE) == 1 && c.count(p, SCROLL) == 1, other + " / " + part + " / " + accessory + " / " + police);
            c.clearInventory(p);
        });
    }

    // ---------------------------------------------------------------- 휴대 장비

    /** 내구도를 정한 곡괭이. */
    private static ItemStack pickaxe(int now, int max) {
        var item = Ctx.item(PICKAXE, 1);
        item.editMeta(org.bukkit.inventory.meta.Damageable.class, meta -> {
            meta.setMaxDamage(max);
            meta.setDamage(max - now);
        });
        return item;
    }

    /** 닳지 않을 확률이 100%인 곡괭이. */
    private static ItemStack lasting() {
        var item = pickaxe(100, 100);
        item.editMeta(meta -> {
            var data = meta.getPersistentDataContainer();
            var state = data.getAdapterContext().newPersistentDataContainer();
            var enchant = data.getAdapterContext().newPersistentDataContainer();
            enchant.set(key("id"), PersistentDataType.STRING, "durability");
            enchant.set(key("buffs"), PersistentDataType.STRING, "KEEP_DURABILITY=100.0");
            state.set(key("enchant"), PersistentDataType.TAG_CONTAINER, enchant);
            state.set(key("uid"), PersistentDataType.STRING, UUID.randomUUID().toString());
            data.set(key("equipment"), PersistentDataType.TAG_CONTAINER, state);
        });
        return item;
    }

    /** 가방 9번 칸의 도구를 개조 창에 올리고 한 번 시도한 뒤의 제목. */
    private static String attempt(Ctx c, Bot p, String target, String wait) {
        put(c, p, 0, scroll("p1_mine_01", target, 3));
        rightClick(c, p);
        pressBag(c, p, 45, 9);
        press(c, p, M_START);
        c.await(() -> titleNow(p).contains(wait), 10_000);
        var title = title(c, p);
        close(c, p);
        return title;
    }

    private static void held(Ctx c, Bot p) {
        c.scenario("EN-held", REFS, () -> {
            config(c, 0, 100);
            c.clearInventory(p);
            put(c, p, 9, pickaxe(980, 1000));
            var once = attempt(c, p, "pickaxe", "줄었습니다");
            var first = describe(find(c, p, PICKAXE));
            c.run(() -> {
                var tool = first(p, PICKAXE);
                p.player().getInventory().clear();
                p.player().getInventory().setItem(9, tool);
            });
            attempt(c, p, "pickaxe", "줄었습니다");
            var second = describe(find(c, p, PICKAXE));
            c.check("EN-held-loss", "휴대 장비는 개조에 실패하면 처음 최대 내구도의 5%씩 줄어든다: 980/1000 → 950/950 → 900/900",
                    first.contains("내구도 950 / 950") && second.contains("내구도 900 / 900"), once + " / " + first + " / " + second);

            c.clearInventory(p);
            put(c, p, 9, pickaxe(1, 1));
            attempt(c, p, "pickaxe", "부서져");
            var ruin = describe(find(c, p, PICKAXE));
            c.check("EN-held-ruin", "최대 내구도가 0이 된 도구는 사라지지 않고 파괴된 채 남는다", c.count(p, PICKAXE) == 1 && ruin.contains("내구도 0 / 0")
                    && ruin.contains("수리할 수 없음"), ruin);

            config(c, 100, 0);
            c.clearInventory(p);
            put(c, p, 9, pickaxe(50, 100));
            put(c, p, 10, Ctx.item("shktown:logging_axe_basic", 1));
            put(c, p, 0, scroll("p1_mine_01", "pickaxe", 3));
            rightClick(c, p);
            pressBag(c, p, 45, 10);
            var wrong = title(c, p);
            pressBag(c, p, 45, 9);
            press(c, p, M_START);
            c.await(() -> titleNow(p).contains("개조 성공"), 10_000);
            close(c, p);
            var modded = describe(find(c, p, PICKAXE));
            c.check("EN-held-mod", "곡괭이 개조서는 도끼에 쓸 수 없고, 곡괭이에 성공하면 수식어와 효과가 붙으며 내구도는 그대로다", wrong.contains("만 넣을 수 있습니다")
                    && modded.startsWith("뾰족한 ") && modded.contains("채광 작업시간") && modded.contains("내구도 50 / 100"), wrong + " / " + modded);

            c.clearInventory(p);
            c.setBalance(p, 50_000);
            put(c, p, 9, pickaxe(100, 100));
            put(c, p, 10, book("lightness", 1, "HANDHELD"));
            npc(c, p, "마법부여장");
            pressBag(c, p, 27, 9);
            pressBag(c, p, 27, 10);
            press(c, p, E_START);
            c.await(() -> titleNow(p).contains("마법부여 완료"), 15_000);
            close(c, p);
            var enchanted = describe(find(c, p, PICKAXE));
            // 돌아온 곡괭이가 이미 손에 있을 수 있으므로 빈 칸으로 옮기고, 효과가 꺼질 시간을 준 뒤 잰다
            c.run(() -> p.player().getInventory().setHeldItemSlot(5));
            c.ticks(5);
            double before = value(c, p, Attribute.MOVEMENT_SPEED);
            c.run(() -> {
                var tool = first(p, PICKAXE);
                p.player().getInventory().clear();
                p.player().getInventory().setItem(0, tool);
                p.player().getInventory().setHeldItemSlot(0);
            });
            boolean faster = c.await(() -> p.player().getAttribute(Attribute.MOVEMENT_SPEED).getValue() > before + 1e-6, T);
            c.run(() -> p.player().getInventory().setHeldItemSlot(1));
            boolean back = becomes(c, p, Attribute.MOVEMENT_SPEED, before);
            c.check("EN-held-enchant", "휴대 장비 인첸트는 주손에 들고 있는 동안만 켜지고 다른 칸으로 바꾸면 꺼진다", faster && back, enchanted + " 빨라짐=" + faster
                    + " 돌아옴=" + back);

            c.clearInventory(p);
            c.run(() -> {
                var inventory = p.player().getInventory();
                inventory.setHeldItemSlot(0);
                inventory.setItem(0, lasting());
                for (int i = 0; i < 20; i++) {
                    p.player().damageItemStack(org.bukkit.inventory.EquipmentSlot.HAND, 1);
                }
            });
            int kept = damage(c, p);
            c.run(() -> {
                p.player().getInventory().setItem(0, pickaxe(100, 100));
                for (int i = 0; i < 20; i++) {
                    p.player().damageItemStack(org.bukkit.inventory.EquipmentSlot.HAND, 1);
                }
            });
            int worn = damage(c, p);
            c.check("EN-held-keep", "내구성 100%면 20번 써도 닳지 않고, 효과가 없으면 20이 닳는다", kept == 0 && worn == 20, "내구성=" + kept + " 없음=" + worn);
            c.clearInventory(p);
        });
    }

    /** 내구도가 없던 때 만든 단검. CraftEngine이 적은 판 번호를 하나 앞으로 돌린다. */
    private static ItemStack oldDagger() {
        var stack = org.bukkit.craftbukkit.inventory.CraftItemStack.asNMSCopy(Ctx.item(DAGGER, 1));
        stack.remove(net.minecraft.core.component.DataComponents.MAX_DAMAGE);
        stack.remove(net.minecraft.core.component.DataComponents.DAMAGE);
        stack.remove(net.minecraft.core.component.DataComponents.WEAPON);
        net.minecraft.world.item.component.CustomData.update(net.minecraft.core.component.DataComponents.CUSTOM_DATA, stack, tag ->
                List.copyOf(tag.keySet()).stream().filter(key -> key.contains("version")).forEach(key -> tag.putInt(key, 3)));
        return org.bukkit.craftbukkit.inventory.CraftItemStack.asBukkitCopy(stack);
    }

    private static void dagger(Ctx c, Bot p) {
        c.scenario("EN-held-dagger", REFS, () -> {
            // 접속할 때의 갱신은 CraftEngine이 봇의 연결을 몰라 건너뛴다. 그때 부르는 갱신을 직접 부른다
            var updated = c.main(() -> {
                var meta = (org.bukkit.inventory.meta.Damageable) Ctx.updated(oldDagger()).getItemMeta();
                return meta.hasMaxDamage() ? meta.getMaxDamage() - meta.getDamage() + " / " + meta.getMaxDamage() : "내구도 없음";
            });
            var target = c.main(() -> {
                var inventory = p.player().getInventory();
                inventory.clear();
                inventory.setHeldItemSlot(0);
                inventory.setItem(0, Ctx.item(DAGGER, 1));
                return p.player().getWorld().spawn(p.player().getLocation().add(1, 0, 0), org.bukkit.entity.Pig.class, pig -> pig.setAI(false));
            });
            c.ticks(25);
            double hurt = c.main(() -> {
                double before = target.getHealth();
                p.player().attack(target);
                return before - target.getHealth();
            });
            c.run(target::remove);
            int worn = damage(c, p);
            c.check("EN-held-dagger", "예전 단검을 갱신하면 가득 찬 내구도 500을 받고, 단검으로 때리면 1 닳는다",
                    updated.equals("500 / 500") && worn == 1, "예전 → " + updated + " / 피해=" + hurt + " 닳은 양=" + worn);
            c.clearInventory(p);
        });
    }

    private static int damage(Ctx c, Bot p) {
        return c.main(() -> ((org.bukkit.inventory.meta.Damageable) p.player().getInventory().getItem(0).getItemMeta()).getDamage());
    }

    // ---------------------------------------------------------------- 새 효과

    private static double value(Ctx c, Bot p, Attribute attribute) {
        return c.main(() -> p.player().getAttribute(attribute).getValue());
    }

    private static boolean becomes(Ctx c, Bot p, Attribute attribute, double expected) {
        return c.await(() -> Math.abs(p.player().getAttribute(attribute).getValue() - expected) < 1e-6, T);
    }

    private static void walk(Ctx c, Bot p, boolean backward) {
        c.run(() -> ((org.bukkit.craftbukkit.entity.CraftPlayer) p.player()).getHandle()
                .setLastClientInput(new net.minecraft.world.entity.player.Input(false, backward, false, false, false, false, false)));
    }

    private static double health(Ctx c, Bot p) {
        return Double.parseDouble(HealthPhases.ph(c, p.id, "health_current"));
    }

    /** 체력을 90으로 맞추고 한 번 떨어진 피해. */
    private static double fall(Ctx c, Bot p) {
        HealthPhases.set(c, p, "health", 90);
        HealthPhases.hit(c, p.id, 6, c.main(() -> DamageSource.builder(DamageType.FALL).build()));
        return 90 - health(c, p);
    }

    private static int jumpCost(Ctx c, Bot p) {
        HealthPhases.set(c, p, "hunger", 90);
        c.run(() -> {
            for (int i = 0; i < 600; i++) {
                var at = p.player().getLocation();
                Bukkit.getPluginManager().callEvent(new com.destroystokyo.paper.event.player.PlayerJumpEvent(p.player(), at, at));
            }
        });
        return 90 - (int) Double.parseDouble(HealthPhases.ph(c, p.id, "hunger").split("/")[0]);
    }

    /** 봇의 틱을 돌리면 몬스터에 닿을 때도 다친다. 저절로 생기는 몬스터를 없애고, 남은 피해는 원인을 적는다. */
    static void calm(Ctx c, Bot p) {
        c.run(() -> {
            var world = p.player().getWorld();
            world.setGameRule(org.bukkit.GameRules.SPAWN_MOBS, false);
            var enemies = world.getEntitiesByClass(org.bukkit.entity.Enemy.class);
            c.plugin.getLogger().info("[시험] 없앤 몬스터: " + enemies.stream()
                    .collect(java.util.stream.Collectors.groupingBy(e -> e.getType().name(), java.util.stream.Collectors.counting())));
            enemies.forEach(org.bukkit.entity.Entity::remove);
            Bukkit.getPluginManager().registerEvents(new Listener() {
                @EventHandler(priority = org.bukkit.event.EventPriority.LOWEST)
                public void onDamage(org.bukkit.event.entity.EntityDamageEvent event) {
                    if (event.getEntity().getUniqueId().equals(p.id)) {
                        var source = event.getDamageSource().getCausingEntity();
                        c.plugin.getLogger().info("[시험] 받은 피해: " + event.getCause() + " " + event.getDamage()
                                + (source == null ? "" : " " + source.getType()));
                    }
                }
            }, c.plugin);
        });
    }

    private static void effects(Ctx c, Bot p) {
        c.console("shktown-tutorial-complete " + p.id); // 튜토리얼 중에는 배고픔이 줄지 않는다
        c.scenario("EN-effects", REFS, () -> {
            c.run(() -> Bukkit.getScheduler().runTaskTimer(c.plugin, task -> {
                if (Bukkit.getPlayer(p.id) != p.player()) {
                    task.cancel(); // 나갔거나 다시 접속했다
                } else {
                    p.tick();
                }
            }, 1, 1));
            c.clearInventory(p);
            c.sleep(3_200);
            double plainFall = fall(c, p);
            int plainJump = jumpCost(c, p);
            hold(c, p, BELT, 1, "장비 착용", "착용했습니다");
            boolean penalty = c.await(() -> max(c, p).equals("92"), T) && becomes(c, p, Attribute.MOVEMENT_SPEED, 0.09);
            c.check("EN-penalty", "최대 체력 -8, 이동속도 -0.01처럼 줄어드는 효과가 그대로 적용된다", penalty,
                    "최대체력=" + max(c, p) + " 이동속도=" + value(c, p, Attribute.MOVEMENT_SPEED));
            c.check("EN-always", "웅크리기 속도 +20%, 수중 호흡 +100%", becomes(c, p, Attribute.SNEAKING_SPEED, 0.36)
                    && becomes(c, p, Attribute.OXYGEN_BONUS, 1), value(c, p, Attribute.SNEAKING_SPEED) + ", " + value(c, p, Attribute.OXYGEN_BONUS));

            walk(c, p, true);
            boolean faster = becomes(c, p, Attribute.MOVEMENT_SPEED, 0.108);
            walk(c, p, false);
            c.check("EN-back", "뒤로 걷는 동안만 이동속도 +20%이고 멈추면 바로 돌아온다", faster && becomes(c, p, Attribute.MOVEMENT_SPEED, 0.09),
                    "뒤로=" + faster + " 뒤=" + value(c, p, Attribute.MOVEMENT_SPEED));

            var home = c.main(() -> p.player().getLocation());
            var spot = c.main(() -> home.clone().add(6, 12, 0).getBlock());
            c.run(() -> {
                spot.getRelative(0, -1, 0).setType(Material.STONE);
                spot.getRelative(0, 0, -1).setType(Material.STONE);
                spot.setBlockData(Material.LADDER.createBlockData("[facing=south]"));
                p.player().teleport(spot.getLocation().add(0.5, 0, 0.5));
            });
            boolean climbing = becomes(c, p, Attribute.GRAVITY, 0.044); // 0.08 - 0.12 × 30%
            var spotType = c.main(() -> spot.getType() + "/" + p.player().getLocation().getBlock().getType() + "/" + p.player().isClimbing());
            c.run(() -> p.player().teleport(home));
            double after = value(c, p, Attribute.GRAVITY);
            boolean stays = c.main(() -> !p.player().isClimbing()) && becomes(c, p, Attribute.GRAVITY, 0.08);
            c.check("EN-climb", "사다리에 있는 동안만 중력이 줄고 순간이동하면 돌아온다", climbing && stays, "사다리=" + climbing + " 직후=" + after + " 블록=" + spotType);

            c.run(() -> {
                spot.setType(Material.WATER, false);
                spot.getRelative(0, 1, 0).setType(Material.AIR, false);
                p.player().teleport(spot.getLocation().add(0.5, 0, 0.5));
            });
            boolean surface = c.await(() -> p.player().isInWater() && p.player().getAttribute(Attribute.WATER_MOVEMENT_EFFICIENCY).getValue() > 0, T);
            double swim = value(c, p, Attribute.WATER_MOVEMENT_EFFICIENCY);
            c.run(() -> p.player().setHealth(p.player().getHealth()));
            c.command(p, "장비 해제 허리", "벗었습니다", T);
            boolean off = becomes(c, p, Attribute.WATER_MOVEMENT_EFFICIENCY, 0) && becomes(c, p, Attribute.SNEAKING_SPEED, 0.3)
                    && becomes(c, p, Attribute.OXYGEN_BONUS, 0) && becomes(c, p, Attribute.MOVEMENT_SPEED, 0.1);
            c.check("EN-swim", "물속에서는 물속 이동 효율이 붙고, 물속에서 장비를 벗으면 모든 값이 원래대로다", surface && off, "효율=" + swim + " 물속=" + surface + " 원래대로=" + off);

            hold(c, p, BELT, 1, "장비 착용", "착용했습니다");
            c.await(() -> p.player().getAttribute(Attribute.WATER_MOVEMENT_EFFICIENCY).getValue() > 0, T);
            EquipmentPhases.die(c, p);
            c.run(() -> {
                p.player().teleport(home);
                for (var block : List.of(spot, spot.getRelative(0, -1, 0), spot.getRelative(0, 0, -1))) {
                    block.setType(Material.AIR, false);
                }
            });
            c.check("EN-effect-death", "물속에서 사망한 뒤 물속 효과가 남지 않고 장비 효과는 이어진다", becomes(c, p, Attribute.WATER_MOVEMENT_EFFICIENCY, 0)
                    && becomes(c, p, Attribute.GRAVITY, 0.08) && becomes(c, p, Attribute.SNEAKING_SPEED, 0.36), "");

            c.sleep(3_200);
            double softFall = fall(c, p);
            int softJump = jumpCost(c, p);
            c.check("EN-fall", "낙하 피해 감소 50%면 절반만 다친다", plainFall > 0 && Math.abs(softFall * 2 - plainFall) <= 1.01,
                    "맨몸=" + plainFall + " 착용=" + softFall);
            c.check("EN-hunger", "배고픔 소모 감소 50%면 같은 점프에 절반만 준다", plainJump > 0 && Math.abs(softJump * 2 - plainJump) <= 2,
                    "맨몸=" + plainJump + " 착용=" + softJump);
        });
    }

    // ---------------------------------------------------------------- 전투

    /** 밀치는 거리를 적는다. */
    private static final class Pushes implements Listener {
        private volatile double last;

        @EventHandler(priority = org.bukkit.event.EventPriority.MONITOR)
        public void onPush(io.papermc.paper.event.entity.EntityPushedByEntityAttackEvent event) {
            var push = event.getKnockback();
            last = Math.hypot(push.getX(), push.getZ());
        }
    }

    private static double punch(Ctx c, Bot p, Bot q, String item, Pushes pushes) {
        HealthPhases.set(c, q, "health", 90);
        c.sleep(700);
        c.run(() -> {
            p.player().getInventory().setItem(0, item == null ? null : Ctx.item(item, 1));
            p.player().getInventory().setHeldItemSlot(0);
            q.player().teleport(p.player().getLocation().add(1, 0, 0));
            q.player().setNoDamageTicks(0);
            pushes.last = 0;
            p.player().attack(q.player());
        });
        c.ticks(3);
        return 90 - health(c, q);
    }

    private static void combat(Ctx c, Bot p) {
        c.scenario("EN-combat", REFS, () -> {
            var q = EquipmentPhases.join(c, "equipfoe");
            c.sleep(3_500);
            var pushes = new Pushes();
            c.run(() -> Bukkit.getPluginManager().registerEvents(pushes, c.plugin));
            double fist = punch(c, p, q, null, pushes);
            double strong = pushes.last;
            double tool = punch(c, p, q, "shktown:logging_axe_e", pushes);
            c.check("EN-fist", "강타 +3은 맨손(1 → 4, 체력 20)에만 더해지고 도구(5, 체력 25)에는 더해지지 않는다", fist == 20 && tool == 25, "맨손=" + fist + " 도구=" + tool);

            c.run(() -> p.player().getInventory().setItem(9, Ctx.item(HAT, 1)));
            c.run(() -> p.player().performCommand("장비"));
            c.ticks(3);
            boolean refused = c.main(() -> p.player().getOpenInventory().getTopInventory().getSize() != 54);
            boolean told = p.saw("전투 중에는 장비창을 열 수 없습니다");
            c.sleep(11_000);
            c.run(() -> p.player().performCommand("장비"));
            c.ticks(3);
            boolean opened = c.main(() -> p.player().getOpenInventory().getTopInventory().getSize() == 54);
            c.run(() -> {
                q.player().getInventory().clear();
                p.player().setNoDamageTicks(0);
                q.player().teleport(p.player().getLocation().add(1, 0, 0));
                q.player().attack(p.player());
            });
            c.ticks(5);
            boolean closed = c.main(() -> p.player().getOpenInventory().getTopInventory().getSize() != 54);
            c.check("EN-combat", "전투 중에는 장비창이 열리지 않고, 열어 둔 창은 맞는 순간 닫히며, 끝나면 다시 열린다", refused && told && opened && closed,
                    "거절=" + refused + " 안내=" + told + " 끝난 뒤 열림=" + opened + " 맞고 닫힘=" + closed);

            c.sleep(11_000);
            c.command(p, "장비 해제 허리", "벗었습니다", T);
            c.ticks(5);
            punch(c, p, q, null, pushes);
            c.check("EN-knockback", "밀치기 +50%면 1.5배로 밀친다", pushes.last > 0 && Math.abs(strong / pushes.last - 1.5) < 0.02,
                    "착용=" + strong + " 맨몸=" + pushes.last);
            c.run(() -> org.bukkit.event.HandlerList.unregisterAll(pushes));
            c.run(q::quit);
            c.clearInventory(p);
            c.sleep(11_000);
        });
    }
}
