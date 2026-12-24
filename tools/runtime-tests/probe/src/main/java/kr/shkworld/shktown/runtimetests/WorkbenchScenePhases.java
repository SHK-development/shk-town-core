package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.CraftingPhases.*;
import static kr.shkworld.shktown.runtimetests.Phases.T;
import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.active;
import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.owned;
import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.resetBots;
import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.startRecipe;
import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.topSize;
import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.wb;
import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.wbInt;

import de.flyingfinger.glyphwork.api.Glyphwork;
import de.flyingfinger.glyphwork.api.Hitbox;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * 작업대 Glyphwork 화면의 안전성 (workbench.md, workbench.yml glyphwork). 실제 Glyphwork로 화면을 열고, 생산 중에 화면을 떠나는
 * 여러 경우에 생산이 멈추고 재료·결과·이용료가 회차 수와 맞는지 본다. 설정은 crafting 단계와 같다 (axe_e 성공 100%, 1초).
 *
 * <p>axe_e 한 번에 드는 것: 구리 3, 목재 3, 망치 1, 도면 1, 이용료 100원. 얻는 것: 도끼 1.
 * 서버 저장소에 shk-workbench 메뉴가 없으면 run.ps1이 값만 보이는 시험용 메뉴를 넣는다.
 * 한계: 다시 그릴 때의 깜빡임과 마우스 위치는 실제 클라이언트에서 본다.
 */
final class WorkbenchScenePhases {
    private static final String REFS = "workbench.md, workbench.yml glyphwork";
    private static final String MENU = "shk-workbench";
    private static final int SETS = 8;
    private static final double MONEY = 10_000;

    private WorkbenchScenePhases() {
    }

    static String run(Ctx c) throws Exception {
        resetBots(c, "ws_main");
        var p = c.join("ws_main");
        c.console("shkpro grant " + p.name + " crafting " + Ctx.ADMIN_REASON);
        c.await(() -> owned(c, p, "crafting") == 1, T);
        c.console("shkpro equip " + p.name + " crafting " + Ctx.ADMIN_REASON);
        c.await(() -> active(c, p, "crafting") == 1, T);

        c.scenario("WS-open", REFS, () -> {
            supply(c, p);
            boolean opened = open(c, p);
            boolean list = wbInt(c, p, "list_count") > 0 && !wb(c, p, "list_1_name").isBlank() && !wb(c, p, "list_1_icon").isBlank();
            c.command(p, "작업대 레시피 axe_e", null, 300);
            c.ticks(5);
            var detail = wb(c, p, "recipe") + " 재료 " + wb(c, p, "input_count") + "줄, 첫 줄 " + wb(c, p, "input_1_owned") + "/"
                    + wb(c, p, "input_1_required") + ", 이용료 " + wb(c, p, "fee") + ", 막힌 이유 [" + wb(c, p, "block") + "]";
            boolean right = wb(c, p, "recipe").equals("axe_e") && wb(c, p, "input_count").equals("4")
                    && wb(c, p, "input_1_owned").equals("24") && wb(c, p, "input_1_required").equals("3")
                    && wb(c, p, "fee").equals("100") && wb(c, p, "block").isEmpty();
            c.command(p, "작업대 필터 craftable", null, 300);
            c.ticks(5);
            boolean filtered = wb(c, p, "filter").equals("craftable") && wb(c, p, "list_count").equals("3")
                    && java.util.Set.of(wb(c, p, "list_1_id"), wb(c, p, "list_2_id"), wb(c, p, "list_3_id"))
                            .equals(java.util.Set.of("axe_e", "hammer_d_a", "casing_small")) && wb(c, p, "list_4_id").isEmpty();
            c.command(p, "작업대 필터 all", null, 300);
            c.ticks(5);
            c.check("WS-open", REFS, opened && list && right && filtered && showing(c, p),
                    "열림=" + opened + " 목록=" + list + " 고른 레시피=" + detail + " 제작 가능만=" + filtered);
            c.command(p, "작업대 닫기", null, 300);
            c.check("WS-close-button", REFS, c.await(() -> closed(c, p) && !showingNow(p), 3_000), "작업대 닫기로 화면과 세션이 함께 닫힘");
        });

        c.scenario("WS-cycle", REFS, () -> {
            int before = begin(c, p);
            boolean twice = c.await(() -> wbInt(c, p, "produced") >= 2, 20_000);
            boolean stays = showing(c, p);
            var gained = wb(c, p, "gained");
            int redraws = p.dialogs - before;
            var chat = List.copyOf(p.chat);
            c.command(p, "작업대 중단", null, 300);
            c.ticks(30);
            var books = books(c, p, wbInt(c, p, "produced"));
            c.check("WS-cycle", REFS, twice && stays && !gained.isBlank() && redraws >= 16 && chat.isEmpty() && books.ok && showing(c, p),
                    "2회 생산=" + twice + " 화면 유지=" + stays + " 얻은 것=[" + gained + "] 다시 그림=" + redraws + " 채팅=" + chat + " " + books.text);
            c.command(p, "작업대 닫기", null, 300);
        });

        if (realMenu()) {
            c.scenario("WS-buttons", REFS, () -> buttons(c, p));
            c.scenario("WS-every-button", REFS, () -> everyButton(c, p));
            c.scenario("BS-reopen-crafting", REFS, () -> {
                c.command(p, "작업대 닫기", null, 300);
                supply(c, p);
                BenchScreenPhases.reopen(c, p, "crafting", () -> c.console("shkworkbench open " + p.name + " " + STATION + " glyphwork"), () -> showingNow(p));
            });
            c.scenario("WS-notice", REFS, () -> notices(c, p));
            c.scenario("WS-license-tab", "CRAFT-REQ-001", () -> licenseTab(c));
            BenchScreenPhases.run(c);
            MenuButtonPhases.run(c);
            PlayedScreenPhases.run(c);
        }

        leave(c, p, "WS-esc", "ESC(대화창의 닫기 동작을 클라이언트처럼 보냄)", p::escape,
                () -> Glyphwork.get().openScene(p.player()) == null && !p.dialogOpen());
        // 다시 그리기(2틱마다)와 엇갈리는 때를 모두 지나도록 누르는 시점을 한 틱씩 옮긴다.
        c.scenario("WS-esc-timing", REFS, () -> {
            var bad = new ArrayList<String>();
            int crossed = 0;
            for (int offset = 0; offset < 12; offset++) {
                begin(c, p);
                c.await(() -> wb(c, p, "state").equals("running"), 5_000);
                c.ticks(3 + offset);
                int made = c.count(p, AXE);
                boolean leftOver = c.main(() -> {
                    p.escape();
                    return p.dialogOpen();
                });
                crossed += leftOver ? 1 : 0;
                c.ticks(3);
                boolean closed = closed(c, p);
                c.ticks(30);
                var books = books(c, p, c.count(p, AXE));
                if (!closed || !books.ok || c.count(p, AXE) - made > 1 || c.main(p::dialogOpen)) {
                    bad.add(offset + "틱: 닫힘=" + closed + " 화면 남음=" + c.main(p::dialogOpen) + " " + books.text);
                }
            }
            c.check("WS-esc-timing", REFS, bad.isEmpty(), "12시점, 다시 그리기와 엇갈린 횟수=" + crossed + " 문제=" + bad);
        });
        leave(c, p, "WS-switch", "다른 Glyphwork 화면을 엶",
                () -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "shkui open shk-settings " + p.name),
                () -> Glyphwork.get().openScene(p.player()) != null && !showingNow(p));
        leave(c, p, "WS-chest", "상자 창을 엶",
                () -> p.player().openInventory(Bukkit.createInventory(null, 27)), () -> topSize(p) == 27);
        c.run(() -> p.player().closeInventory());
        var home = c.main(() -> p.player().getLocation());
        leave(c, p, "WS-away", "작업대에서 30칸 떨어짐", () -> p.player().teleport(home.clone().add(30, 0, 0)), () -> !showingNow(p));
        c.run(() -> p.player().teleport(home));

        c.scenario("WS-full", REFS, () -> {
            supply(c, p);
            open(c, p);
            c.run(() -> {
                var inventory = p.player().getInventory();
                for (int slot = 0; slot < 36; slot++) {
                    if (inventory.getItem(slot) == null) {
                        inventory.setItem(slot, new ItemStack(Material.DIRT, 64));
                    }
                }
                // 망치나 도면이 비우는 칸도 결과가 들어갈 자리다. 한 묶음으로 만들어 자리가 나지 않게 한다.
                for (int slot = 0; slot < 36; slot++) {
                    var stack = inventory.getItem(slot);
                    if (stack != null && stack.getType() != Material.DIRT && stack.getAmount() == 1) {
                        stack.setAmount(2);
                    }
                }
            });
            var before = held(c, p);
            startRecipe(c, p, "axe_e");
            c.ticks(40);
            var after = held(c, p);
            c.check("WS-full", REFS, !wb(c, p, "state").equals("running") && before.equals(after) && c.balance(p) == MONEY
                            && !wb(c, p, "block").isBlank() && showing(c, p),
                    "상태=" + wb(c, p, "state") + "(" + wb(c, p, "reason") + ") 안내=[" + wb(c, p, "block") + "] 전=" + before + " 뒤=" + after
                            + " 잔액=" + c.balance(p));
            c.command(p, "작업대 닫기", null, 300);
        });

        c.scenario("WS-spam", REFS, () -> {
            supply(c, p);
            open(c, p);
            c.command(p, "작업대 레시피 axe_e", null, 300);
            for (int round = 0; round < 12; round++) {
                c.run(() -> {
                    for (int press = 0; press < 10; press++) {
                        p.player().performCommand("작업대 시작");
                    }
                    p.player().performCommand("작업대 중단");
                    p.player().performCommand("작업대 시작");
                    p.player().performCommand("작업대 레시피 axe_e");
                });
                c.ticks(4);
            }
            c.run(() -> p.player().performCommand("작업대 시작"));
            c.await(() -> c.count(p, AXE) >= 1, 10_000);
            c.command(p, "작업대 중단", null, 300);
            c.ticks(30);
            var books = books(c, p, c.count(p, AXE));
            c.check("WS-spam", REFS, books.ok && c.count(p, AXE) >= 1 && showing(c, p), "한 틱에 열 번씩 눌러도 " + books.text);
            c.command(p, "작업대 닫기", null, 300);
        });

        c.scenario("WS-quit", REFS, () -> {
            begin(c, p);
            c.await(() -> wbInt(c, p, "produced") >= 1, 20_000);
            c.ticks(8);
            c.run(p::quit);
            c.ticks(40);
            var back = c.join(p.name);
            c.ticks(20);
            var books = books(c, back, c.count(back, AXE));
            c.check("WS-quit", REFS, books.ok && c.count(back, AXE) >= 1 && closed(c, back), "생산 중 접속 종료 뒤 다시 들어와 " + books.text);
            boolean again = open(c, back);
            c.check("WS-reopen", REFS, again, "다시 들어온 뒤 작업대를 다시 열 수 있음=" + again);
            c.command(back, "작업대 닫기", null, 300);
            c.ticks(10);

            c.console("shkworkbench open " + back.name + " " + STATION + " menu");
            boolean chest = c.await(() -> topSize(back) >= 27, T);
            c.check("WS-menu", REFS, chest && !showing(c, back), "같은 작업대를 menu로 열면 기존 상자 화면=" + chest);
            c.run(() -> back.player().closeInventory());
            c.ticks(10);
            missing(c, back);
        });
        return "stop";
    }

    /** 메뉴 파일이 없으면 잠시 기다린 뒤 작업대를 닫아 자리를 비운다. */
    private static void missing(Ctx c, Bot bot) throws java.io.IOException {
        var file = Bukkit.getPluginManager().getPlugin("SHKTown").getDataFolder().toPath().resolve("workbench.yml");
        var shipped = Files.readString(file);
        try {
            Files.writeString(file, shipped.replaceFirst("menu: '?" + MENU + "'?", "menu: shk-no-such-menu"));
            c.console("shktown reload workbench " + Ctx.ADMIN_REASON);
            c.ticks(20);
            c.run(bot::take);
            c.console("shkworkbench open " + bot.name + " " + STATION + " glyphwork");
            boolean held = c.await(() -> !closed(c, bot), T);
            boolean freed = c.await(() -> closed(c, bot), 10_000);
            c.check("WS-missing-menu", REFS, held && freed, "열림=" + held + " 화면이 없어 닫힘=" + freed + " 안내=" + c.main(bot::take));
        } finally {
            Files.writeString(file, shipped);
            c.console("shktown reload workbench " + Ctx.ADMIN_REASON);
            c.ticks(20);
        }
    }

    /** 생산 중에 화면을 떠난다: 세션이 닫히고, 그 뒤로 아무것도 더 쓰거나 얻지 않으며, 쓴 것과 얻은 것이 맞는다. */
    private static void leave(Ctx c, Bot p, String id, String how, Runnable leave, java.util.function.BooleanSupplier after) {
        c.scenario(id, REFS, () -> {
            begin(c, p);
            boolean made = c.await(() -> wbInt(c, p, "produced") >= 1, 20_000);
            c.ticks(8);
            int axes = c.count(p, AXE);
            c.run(leave);
            c.ticks(3);
            boolean closed = closed(c, p);
            c.ticks(60);
            var books = books(c, p, c.count(p, AXE));
            boolean state = c.main(after::getAsBoolean);
            c.check(id, REFS, made && closed && state && c.count(p, AXE) == axes && books.ok,
                    how + ": 3틱 안에 닫힘=" + closed + " 그 뒤 화면=" + state + " 떠날 때 도끼=" + axes + " " + books.text);
        });
    }

    /** 재료를 채우고 화면을 열어 생산을 시작한다. @return 시작 전까지 받은 대화창 수 */
    /** run.ps1이 넣는 시험용 메뉴가 아니라 서버 저장소의 메뉴인가. */
    private static boolean realMenu() throws java.io.IOException {
        return Files.readString(java.nio.file.Path.of("plugins/Glyphwork/menus/" + MENU + ".yml")).contains("작업대 시작");
    }

    /** 명령 없이 메뉴의 단추만 눌러 목록, 레시피, 가공 시작, 중단, 목록, 닫기까지 간다. 사이마다 두 번 넘게 다시 그려도 보던 쪽이 남아야 한다. */
    private static void buttons(Ctx c, Bot p) {
        supply(c, p);
        open(c, p);
        c.ticks(25);
        int row = 1;
        while (row <= 6 && !wb(c, p, "list_" + row + "_id").equals("axe_e")) {
            row++;
        }
        // 닫기, 필터 둘(지금 켜진 필터의 단추는 메뉴가 숨김), 그 아래 레시피 줄
        int list = press(c, p, 2 + row);
        c.ticks(25);
        boolean picked = wb(c, p, "recipe").equals("axe_e");
        int detail = press(c, p, -1);
        boolean started = c.await(() -> wb(c, p, "state").equals("running"), 3_000);
        boolean twice = c.await(() -> wbInt(c, p, "produced") >= 2, 20_000);
        int running = press(c, p, -1);
        boolean stopped = c.await(() -> !wb(c, p, "state").equals("running"), 3_000);
        c.ticks(25);
        var books = books(c, p, wbInt(c, p, "produced"));
        press(c, p, 0);
        c.ticks(25);
        int again = press(c, p, 0);
        boolean left = c.await(() -> closed(c, p) && !showingNow(p), 3_000);
        c.check("WS-buttons", REFS, picked && started && twice && stopped && books.ok && again == list && left,
                "레시피 고름=" + picked + " 가공 시작=" + started + " 2회 생산=" + twice + " 중단=" + stopped + " 닫힘=" + left
                        + " 누를 곳 수 목록=" + list + " 상세=" + detail + " 가공 중=" + running + " 돌아온 목록=" + again + " " + books.text);
    }

    /**
     * 제작대 화면의 단추를 하나도 빼지 않고 실제로 누른다. 누를 때마다 상태가 바뀌었는지와 사용법 안내가 나오지 않았는지를 보고,
     * 어긋나도 끝까지 눌러 한 번에 모은다. 메뉴가 명령을 잘못 보내는 것은 명령을 직접 치는 시험으로는 드러나지 않는다.
     */
    private static void everyButton(Ctx c, Bot p) {
        supply(c, p);
        c.give(p, PROTECT, 2);
        open(c, p);
        c.ticks(25);
        var presses = new Presses(c, p);
        presses.press("즐겨찾기만", 1, () -> wb(c, p, "filter").equals("favorite"));
        presses.press("제작 가능만", 2, () -> wb(c, p, "filter").equals("craftable"));
        presses.press("전체", 1, () -> wb(c, p, "filter").equals("all"));
        presses.press("다음 쪽", -1, () -> wb(c, p, "page").equals("2"));
        presses.press("이전 쪽", wbInt(c, p, "pages") > 2 ? -2 : -1, () -> wb(c, p, "page").equals("1"));

        int list = c.main(() -> p.buttons().size());
        int axe = 0;
        // 열면 첫 줄이 이미 골라져 있으므로 아래 줄부터 누른다
        for (int row = 6; row >= 1; row--) {
            var id = wb(c, p, "list_" + row + "_id");
            if (id.isEmpty()) {
                continue;
            }
            axe = id.equals("axe_e") ? row : axe;
            presses.press(row + "번째 레시피", 2 + row, () -> wb(c, p, "recipe").equals(id));
            presses.press(row + "번째에서 목록으로", 0, () -> c.main(() -> p.buttons().size()) == list);
        }
        // 재료가 없는 레시피의 회색 시작 단추는 이유를 보여야 한다
        int other = axe == 1 ? 2 : 1;
        presses.open("재료 없는 레시피", 2 + other);
        c.run(p::take);
        press(c, p, -1);
        c.ticks(10);
        presses.note("재료 없이 시작", !wb(c, p, "state").equals("running") && !wb(c, p, "block").isBlank());
        presses.open("목록", 0);

        presses.open("axe_e", 2 + axe);
        presses.press("별 켜기", 1, () -> wb(c, p, "favorite").equals("yes"));
        presses.open("목록", 0);
        presses.open("즐겨찾기만", 1);
        presses.note("즐겨찾기 목록에 보임", wb(c, p, "list_count").equals("1") && wb(c, p, "list_1_id").equals("axe_e"));
        presses.open("전체", 1);
        presses.open("axe_e", 2 + axe);
        presses.press("별 끄기", 1, () -> wb(c, p, "favorite").equals("no"));
        presses.press("보호권 켜기", 2, () -> wb(c, p, "protect").equals("on"));
        presses.press("보호권 끄기", 2, () -> wb(c, p, "protect").equals("off"));
        // 1초에 하나씩 만드는 동안 단추를 다 누를 만큼 더 준다. 망치와 도면은 겹치지 않아 많이 주면 가방이 찬다
        c.give(p, COPPER, 15);
        c.give(p, LUMBER, 15);
        c.give(p, HAMMER_E, 5);
        c.give(p, BP_AXE, 5);
        presses.press("시작", -1, () -> wb(c, p, "state").equals("running"));
        // 만드는 중에는 목록 단추가 없다: 별, 보호권, 중단
        presses.press("만드는 중 별 켜기", 0, () -> wb(c, p, "favorite").equals("yes"));
        presses.press("만드는 중 별 끄기", 0, () -> wb(c, p, "favorite").equals("no"));
        presses.press("만드는 중 보호권 켜기", 1, () -> wb(c, p, "protect").equals("on"));
        presses.press("만드는 중 보호권 끄기", 1, () -> wb(c, p, "protect").equals("off"));
        presses.press("중단", -1, () -> !wb(c, p, "state").equals("running"));
        presses.open("목록", 0);
        presses.press("닫기", 0, () -> closed(c, p) && !showingNow(p));
        c.check("WS-every-button", REFS, presses.bad.isEmpty(), "누른 단추 " + presses.count + "번, 어긋난 것 " + presses.bad);
        c.command(p, "작업대 닫기", null, 300);
    }

    /** 단추를 누른 기록. */
    private static final class Presses {
        private final Ctx c;
        private final Bot bot;
        private final List<String> bad = new ArrayList<>();
        private int count;

        Presses(Ctx c, Bot bot) {
            this.c = c;
            this.bot = bot;
        }

        /** @param after 누른 뒤에만 참이어야 하는 것. 누르기 전부터 참이면 누른 효과를 볼 수 없으므로 어긋난 것으로 적는다 */
        void press(String name, int index, java.util.function.BooleanSupplier after) {
            boolean already = after.getAsBoolean();
            open(name, index);
            boolean changed = c.await(after, 3_000);
            if (already || !changed) {
                bad.add(name + ": " + (already ? "누르기 전부터 그 상태" : "상태가 바뀌지 않음") + ", 안내=" + c.main(() -> List.copyOf(bot.take())));
            }
            c.ticks(10);
        }

        /** 다른 단추를 보러 가려고 누른다. 사용법 안내만 살핀다. */
        void open(String name, int index) {
            c.run(bot::take);
            count++;
            try {
                WorkbenchScenePhases.press(c, bot, index);
            } catch (RuntimeException none) {
                bad.add(name + ": " + none.getMessage());
            }
            c.ticks(10);
            if (bot.saw("/작업대 [")) {
                bad.add(name + ": 사용법 안내가 나옴");
            }
        }

        void note(String name, boolean right) {
            if (!right || bot.saw("/작업대 [")) {
                bad.add(name + ": 안내=" + c.main(() -> List.copyOf(bot.take())));
            }
        }
    }

    /**
     * 제작자 상점의 라이센스 탭에서 산다. 명령은 치지 않고 화면의 단추만 누른다. 취소와 돈이 모자랄 때는 아무것도 줄지 않고,
     * 구매를 같은 순간에 두 번 눌러도 돈과 재료가 한 번만 빠져야 한다.
     */
    private static void licenseTab(Ctx c) {
        String certificate = "shktown:crafting_license";
        String lumberD = "shktown:woodworking_lumber_d";
        resetBots(c, "ws_buyer");
        var p = c.join("ws_buyer");
        c.clearInventory(p);
        c.give(p, LUMBER, 60);
        c.give(p, lumberD, 20);
        c.give(p, COPPER, 20);
        c.setBalance(p, 499_999);
        java.util.function.Supplier<String> state = () -> "잔액 " + c.balance(p) + ", 목재 " + c.count(p, LUMBER) + "/" + c.count(p, lumberD)
                + ", 구리 " + c.count(p, COPPER) + ", 자격증 " + c.count(p, certificate) + ", 보유 " + owned(c, p, "crafting");
        c.console("glyphwork menu shk-crafting-shop " + p.name);
        boolean tab = c.await(() -> c.main(() -> spot(p, 52, 0)) >= 0, T);
        pressAt(c, p, 52, 0);
        boolean offered = c.await(() -> c.main(() -> spot(p, 16, 160)) >= 0, T);
        pressAt(c, p, 16, 160);
        boolean asked = c.await(() -> c.main(() -> spot(p, 128, 176)) >= 0, T);
        pressAt(c, p, 128, 176);
        boolean cancelled = c.await(() -> c.main(() -> spot(p, 128, 176)) < 0 && spotNow(c, p, 16, 160), T);
        c.ticks(40);
        var untouched = "잔액 499999.0, 목재 60/20, 구리 20, 자격증 0, 보유 0";
        var afterCancel = state.get();

        pressAt(c, p, 16, 160);
        c.await(() -> spotNow(c, p, 48, 176), T);
        c.run(p::take);
        pressAt(c, p, 48, 176);
        c.ticks(60);
        var poor = state.get();
        boolean poorChat = c.main(() -> !p.chat.isEmpty());
        var poorScreen = PlayedScreenPhases.texts(c, p);
        boolean poorShown = String.join("", poorScreen).replace(" ", "").contains("구매하지못했습니다");
        var poorNotice = c.main(() -> List.copyOf(p.take()));

        c.setBalance(p, 1_200_000);
        c.await(() -> spotNow(c, p, 16, 160), T);
        pressAt(c, p, 16, 160);
        c.await(() -> spotNow(c, p, 48, 176), T);
        c.run(p::take);
        c.run(() -> {
            var twice = p.buttons().get(spot(p, 48, 176));
            p.send(twice);
            p.send(twice);
        });
        boolean bought = c.await(() -> c.count(p, certificate) == 1 && owned(c, p, "crafting") == 1, T);
        c.ticks(60);
        var paid = state.get();
        boolean gone = c.await(() -> !spotNow(c, p, 16, 160), T);
        c.check("WS-license-tab", "CRAFT-REQ-001", tab && offered && asked && cancelled && afterCancel.equals(untouched)
                        && poor.equals(untouched) && !poorNotice.isEmpty() && !poorChat && poorShown && bought && gone
                        && paid.equals("잔액 700000.0, 목재 10/5, 구리 5, 자격증 1, 보유 1"),
                "탭=" + tab + " 구매 단추=" + offered + " 확인 창=" + asked + " 취소=" + cancelled + " 취소 뒤 [" + afterCancel
                        + "] 1원 모자랄 때 [" + poor + "] 안내=" + poorNotice + " 창 안에 보임=" + poorShown + " 채팅에도 감=" + poorChat + " 두 번 눌러 산 뒤 [" + paid + "] 구매 단추 사라짐=" + gone
                        + " 안내=" + c.main(() -> List.copyOf(p.take())));
    }

    /** 화면에서 이 자리에 보이는 단추가 {@link Bot#buttons()}의 몇 번째인가. 없으면 -1. */
    private static int spot(Bot p, int x, int y) {
        var scene = Glyphwork.get().openScene(p.player());
        if (scene == null) {
            return -1;
        }
        var here = scene.elements().stream().filter(Hitbox.class::isInstance).map(Hitbox.class::cast)
                .filter(hitbox -> hitbox.x() == x && hitbox.y() == y && hitbox.onClick() != null).map(Hitbox::onClick).toList();
        var buttons = p.buttons();
        for (int i = 0; i < buttons.size(); i++) {
            var action = action(buttons.get(i));
            if (here.stream().anyMatch(click -> click == action)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * 이 단추를 누르면 실행될 메뉴 동작. 받은 단추의 순서는 화면의 자리와 다르므로, 서버가 단추마다 기억하는
     * 콜백을 id로 찾고 그 안에 담긴 동작을 꺼낸다. 메뉴 화면의 단추가 아니거나 이미 지난 단추면 null.
     */
    private static Object action(net.minecraft.network.chat.ClickEvent.Custom button) {
        try {
            var id = button.payload().flatMap(net.minecraft.nbt.Tag::asCompound)
                    .flatMap(tag -> tag.read("id", net.minecraft.core.UUIDUtil.CODEC)).orElse(null);
            var manager = io.papermc.paper.adventure.providers.ClickCallbackProviderImpl.ADVENTURE_CLICK_MANAGER;
            var callbacks = manager.getClass().getSuperclass().getDeclaredField("callbacks");
            callbacks.setAccessible(true);
            var entry = id == null ? null : ((java.util.Map<?, ?>) callbacks.get(manager)).get(id);
            if (entry == null) {
                return null;
            }
            var stored = entry.getClass().getDeclaredField("callback");
            stored.setAccessible(true);
            var callback = stored.get(entry);
            for (var field : callback.getClass().getDeclaredFields()) {
                if (java.util.function.Consumer.class.isAssignableFrom(field.getType())) {
                    field.setAccessible(true);
                    return field.get(callback);
                }
            }
            return null;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 단추를 못 찾았을 때 화면에 무엇이 있었는지. */
    private static String seen(Bot p) {
        var scene = Glyphwork.get().openScene(p.player());
        var actions = p.buttons().stream().map(WorkbenchScenePhases::action).toList();
        return scene == null ? "열린 화면 없음" : scene.id() + " 받은 단추 " + actions.size() + "개, 보이는 자리 " + scene.elements().stream()
                .filter(Hitbox.class::isInstance).map(Hitbox.class::cast).filter(hitbox -> actions.contains(hitbox.onClick()))
                .map(hitbox -> hitbox.x() + "," + hitbox.y()).distinct().toList();
    }

    static boolean spotNow(Ctx c, Bot p, int x, int y) {
        return c.main(() -> spot(p, x, y)) >= 0;
    }

    static void pressAt(Ctx c, Bot p, int x, int y) {
        int at = c.main(() -> spot(p, x, y));
        if (at < 0) {
            throw new IllegalStateException("단추가 없습니다: " + x + "," + y + " " + p.name + " " + c.main(() -> seen(p)));
        }
        press(c, p, at);
        c.ticks(10);
    }

    /** 안내는 화면의 칸에 다 들어가면 화면에만, 넘치거나 칸이 없는 쪽이면 채팅으로 온다 (개발자 2026-12-24). */
    private static void notices(Ctx c, Bot p) {
        open(c, p);
        c.ticks(25);
        var fits = chatAfter(c, p, "작업대 레시피 notice_unknown");
        c.ticks(10);
        var overflows = chatAfter(c, p, "작업대 레시피 " + "notice_unknown_".repeat(8));
        c.console("shkui open shk-phone-notebook " + p.name);
        boolean phone = c.await(() -> Glyphwork.get().openScene(p.player()) != null && !showingNow(p), T);
        c.ticks(10);
        var noArea = chatAfter(c, p, "작업대 레시피 notice_unknown");
        c.check("WS-notice", REFS, fits.isEmpty() && overflows.size() == 1 && phone && noArea.size() == 1,
                "두 줄 칸에 들어가는 안내의 채팅=" + fits + " 넘치는 안내의 채팅=" + overflows + " 안내 칸이 없는 수첩 생활 탭(열림=" + phone
                        + ")의 채팅=" + noArea);
        c.run(() -> Glyphwork.get().close(p.player()));
    }

    private static java.util.List<String> chatAfter(Ctx c, Bot p, String command) {
        c.run(() -> {
            p.take();
            p.player().performCommand(command);
        });
        c.ticks(12);
        return c.main(() -> java.util.List.copyOf(p.chat));
    }

    /** @param index 위에서부터 0. 음수면 아래에서부터 -1. @return 그때 누를 수 있던 곳의 수 */
    private static int press(Ctx c, Bot p, int index) {
        return c.main(() -> {
            var shown = p.buttons();
            int at = index < 0 ? shown.size() + index : index;
            if (at < 0 || at >= shown.size()) {
                throw new IllegalStateException("누를 단추가 없습니다: " + index + ", 화면의 단추 " + shown.size() + "개");
            }
            p.send(shown.get(at));
            return shown.size();
        });
    }

    private static int begin(Ctx c, Bot p) {
        supply(c, p);
        open(c, p);
        int before = p.dialogs;
        c.run(p::take);
        startRecipe(c, p, "axe_e");
        return before;
    }

    private static void supply(Ctx c, Bot p) {
        c.clearInventory(p);
        c.give(p, COPPER, 3 * SETS);
        c.give(p, LUMBER, 3 * SETS);
        c.give(p, HAMMER_E, SETS);
        c.give(p, BP_AXE, SETS);
        c.setBalance(p, MONEY);
    }

    private static boolean open(Ctx c, Bot p) {
        c.console("shkworkbench open " + p.name + " " + STATION + " glyphwork");
        return c.await(() -> showingNow(p) && !closed(c, p), T);
    }

    private static boolean closed(Ctx c, Bot p) {
        return wb(c, p, "state").equals("closed");
    }

    private static boolean showing(Ctx c, Bot p) {
        return c.main(() -> showingNow(p));
    }

    private static boolean showingNow(Bot p) {
        var player = p.player();
        var scene = player == null ? null : Glyphwork.get().openScene(player);
        return scene != null && scene.id().startsWith("menu:" + MENU);
    }

    private static java.util.List<Integer> held(Ctx c, Bot p) {
        var held = new ArrayList<Integer>();
        for (var id : java.util.List.of(COPPER, LUMBER, HAMMER_E, BP_AXE, AXE)) {
            held.add(c.count(p, id));
        }
        return held;
    }

    private record Books(boolean ok, String text) {
    }

    /** 쓴 재료·망치·도면·돈이 만든 수와 맞는가. */
    private static Books books(Ctx c, Bot p, int made) {
        var held = held(c, p);
        double spent = MONEY - c.balance(p);
        boolean ok = held.equals(java.util.List.of(3 * (SETS - made), 3 * (SETS - made), SETS - made, SETS - made, made)) && spent == 100 * made;
        return new Books(ok, "만든 수=" + made + " 남은 구리·목재·망치·도면, 도끼=" + held + " 쓴 돈=" + spent);
    }
}
