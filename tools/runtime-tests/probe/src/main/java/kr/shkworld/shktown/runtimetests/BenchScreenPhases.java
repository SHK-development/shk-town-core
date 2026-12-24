package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.BenchPlacePhases.place;
import static kr.shkworld.shktown.runtimetests.BenchPlacePhases.use;
import static kr.shkworld.shktown.runtimetests.BenchPlacePhases.worker;
import static kr.shkworld.shktown.runtimetests.Phases.T;
import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.resetBots;
import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.topSize;
import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.wb;
import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.wbInt;
import static kr.shkworld.shktown.runtimetests.WorkbenchScenePhases.pressAt;
import static kr.shkworld.shktown.runtimetests.WorkbenchScenePhases.spotNow;

import de.flyingfinger.glyphwork.api.Glyphwork;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryType;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * 목재 가공대·용광로·재활용 작업대의 Glyphwork 화면과 요리 레시피 목록 화면 (workbench.md, workbench.yml glyphwork).
 * {@code workbench-scene} 단계에서 돈다. 등록한 블록을 우클릭해 열고, 명령은 치지 않고 화면에 보이는 단추만 자리로 찾아 누른다.
 *
 * <p>자리는 서버 저장소 {@code tools/ui/gen_bench_menu.py}의 배치다. 가공 시간은 run.ps1이 1초로 줄이고 확률은 실제 값이다.
 */
final class BenchScreenPhases {
    private static final String REFS = "workbench.md, workbench.yml glyphwork";
    private static final String COOK_REFS = "COOK-REQ-011·012, workbench.yml glyphwork";
    private static final String CARROT = "shktown:farming_carrot";
    private static final String COAL = "shktown:mining_coal";
    private static final double MONEY = 100_000;
    private static final int[] CLOSE = {192, 5}, ALL = {8, 26}, FAVORITE = {88, 26}, CRAFTABLE = {168, 26};
    private static final int[] PREVIOUS = {56, 190}, NEXT = {160, 190}, BACK = {8, 5}, STAR = {216, 5}, START = {8, 190};

    private BenchScreenPhases() {
    }

    /** @param inputs 한 회분에 드는 것 @param exact 실패해도 재료를 모두 쓰는 작업대인가 (재활용) */
    private record Bench(String license, String menu, String recipe, Map<String, Integer> inputs, List<String> outputs, int fee, boolean exact) {
    }

    private static final Bench WOOD = new Bench("woodworking", "shk-workbench-woodworking", "lumber_e",
            Map.of("shktown:log_e", 8), List.of("shktown:woodworking_lumber_e"), 0, false);
    private static final Bench SMELT = new Bench("smelting", "shk-workbench-smelting", "copper_ingot",
            Map.of(COAL, 2, "shktown:mining_copper_ore", 1), List.of("shktown:smelting_copper_ingot"), 0, false);
    private static final Bench RECYCLE = new Bench("recycling", "shk-workbench-recycling", "empty_can",
            Map.of("shktown:recycling_empty_can", 1, "shktown:crafting_hammer_d", 1),
            List.of("shktown:recycling_aluminum_piece", "shktown:smelting_aluminum"), 100, true);

    static void run(Ctx c) {
        resetBots(c, "bs_wood", "bs_smelt", "bs_smelt2", "bs_recycle", "bs_recycle2", "bs_unused");
        var admin = c.join("bench_admin", "shktown.mapsetup", "shktown.admin");
        var world = c.main(() -> admin.player().getWorld());
        var wood = new Location(world, 3, -60, 3);
        c.run(() -> wood.getBlock().setType(Material.CRAFTING_TABLE));
        var furnace = place(c, admin, "wb_smelting_furnace", TransitProbe.ground(c, world, 46.5, 40.5), Material.FURNACE);
        var recycler = place(c, admin, "wb_recycling_bench", TransitProbe.ground(c, world, 40.5, 40.5), Material.CRAFTING_TABLE);

        var carpenter = worker(c, "bs_wood", "woodworking");
        var smith = worker(c, "bs_smelt", "smelting");
        var recycles = worker(c, "bs_recycle", "recycling");
        c.scenario("BS-woodworking", REFS, () -> everyButton(c, carpenter, WOOD, wood));
        c.scenario("BS-smelting", REFS, () -> everyButton(c, smith, SMELT, furnace));
        c.scenario("BS-recycling", REFS, () -> everyButton(c, recycles, RECYCLE, recycler));
        c.scenario("BS-furnace-shared", REFS, () -> shared(c, smith, worker(c, "bs_smelt2", "smelting"), furnace));
        c.scenario("BS-one-user", REFS, () -> oneUser(c, recycles, worker(c, "bs_recycle2", "recycling"), recycler));
        c.scenario("BS-certificate-unused", "프리알파 재검증 65", () -> certificateUnused(c, wood));
        c.scenario("BS-cooking-list", COOK_REFS, () -> cookingList(c));
        c.scenario("BS-cooking-star", COOK_REFS, () -> cookingStar(c));
        c.scenario("BS-cooking-stations", COOK_REFS, () -> cookingStations(c));
        c.scenario("BS-cooking-notice", COOK_REFS, () -> cookingNotice(c));
    }

    // ---- 목재 가공대, 용광로, 재활용

    /** 목록과 상세 화면의 단추를 모두 눌러 보고, 한 번 이상 가공한 뒤 재료와 돈이 맞는지 센다. */
    private static void everyButton(Ctx c, Bot p, Bench bench, Location at) {
        int sets = 8;
        supply(c, p, bench, sets);
        use(c, p, at);
        boolean opened = c.await(() -> showing(p, bench.menu), T);
        c.ticks(25);
        var press = new Presses(c, p);
        press.press("즐겨찾기", FAVORITE, () -> wb(c, p, "filter").equals("favorite"));
        press.press("가능", CRAFTABLE, () -> wb(c, p, "filter").equals("craftable"));
        press.note("가능 목록", wb(c, p, "list_1_id").equals(bench.recipe) && wbInt(c, p, "list_count") == 1);
        press.press("전체", ALL, () -> wb(c, p, "filter").equals("all"));
        int rows = 0;
        int pages = Math.max(1, wbInt(c, p, "pages"));
        for (int page = 1; page <= pages; page++) {
            // 열면 첫 줄이 이미 골라져 있으므로 아래 줄부터 누른다
            for (int row = 6; row >= 1; row--) {
                var id = wb(c, p, "list_" + row + "_id");
                if (id.isEmpty()) {
                    continue;
                }
                rows++;
                press.press(id, row(row), () -> wb(c, p, "recipe").equals(id) && spotNow(c, p, BACK[0], BACK[1]) && spotNow(c, p, STAR[0], STAR[1]));
                if (!wb(c, p, "block").isEmpty()) {
                    press.open(id + " 시작 거절", START);
                    press.note(id + " 시작 거절", !wb(c, p, "state").equals("running"));
                }
                press.press(id + "에서 목록", BACK, () -> !spotNow(c, p, BACK[0], BACK[1]) && spotNow(c, p, CLOSE[0], CLOSE[1]));
            }
            if (page < pages) {
                int next = page + 1;
                press.press("다음 쪽", NEXT, () -> wbInt(c, p, "page") == next);
            }
        }
        for (int page = pages - 1; page >= 1; page--) {
            int previous = page;
            press.press("이전 쪽", PREVIOUS, () -> wbInt(c, p, "page") == previous);
        }

        press.open("가능", CRAFTABLE);
        press.open(bench.recipe, row(1));
        press.press("별 켜기", STAR, () -> wb(c, p, "favorite").equals("yes"));
        press.press("별 끄기", STAR, () -> wb(c, p, "favorite").equals("no"));
        press.press("시작", START, () -> wb(c, p, "state").equals("running"));
        press.press("만드는 중 별 켜기", STAR, () -> wb(c, p, "favorite").equals("yes"));
        press.press("만드는 중 별 끄기", STAR, () -> wb(c, p, "favorite").equals("no"));
        boolean twice = c.await(() -> done(c, p) >= 2, 20_000);
        boolean running = wb(c, p, "state").equals("running");
        if (running) {
            press.press("중단", START, () -> !wb(c, p, "state").equals("running"));
        }
        c.ticks(30);
        var books = books(c, p, bench, sets);
        press.press("목록", BACK, () -> spotNow(c, p, CLOSE[0], CLOSE[1]));
        press.press("닫기", CLOSE, () -> wb(c, p, "state").equals("closed") && !anyScreen(p));

        // 가공 중에 ESC를 누르면 멈추고, 만든 만큼만 줄어야 한다
        supply(c, p, bench, sets);
        use(c, p, at);
        c.await(() -> showing(p, bench.menu), T);
        c.ticks(25);
        press.open("가능", CRAFTABLE);
        press.open(bench.recipe, row(1));
        press.press("다시 시작", START, () -> wb(c, p, "state").equals("running"));
        c.await(() -> done(c, p) >= 1, 20_000);
        c.run(p::escape);
        boolean left = c.await(() -> wb(c, p, "state").equals("closed") && !anyScreen(p), 3_000);
        c.ticks(40);
        var held = held(c, p, bench);
        c.ticks(40);
        boolean still = held.equals(held(c, p, bench)) && !anyScreenNow(c, p);
        c.check("BS-" + bench.license, REFS, opened && rows >= 2 && twice && books.isEmpty() && left && still && press.bad.isEmpty(),
                "블록 우클릭으로 열림=" + opened + " 레시피 " + rows + "줄(" + pages + "쪽) 누른 단추 " + press.count + "번, 어긋난 것 " + press.bad
                        + " 2회 이상 가공=" + twice + " 재료·돈 어긋남=" + books + " 가공 중 ESC로 닫힘=" + left + " 닫힌 뒤 그대로=" + still);
        c.command(p, "작업대 닫기", null, 300);
        reopen(c, p, bench.license, () -> use(c, p, at), () -> showing(p, bench.menu));
    }

    /** 상세 화면에서 ESC로 닫거나 만드는 중에 ESC로 닫았다가 다시 열면 늘 목록부터 보여야 한다. */
    static void reopen(Ctx c, Bot p, String license, Runnable open, BooleanSupplier shown) {
        var wrong = new ArrayList<String>();
        for (var how : List.of("처음", "상세에서 ESC", "만드는 중 ESC")) {
            open.run();
            boolean opened = c.await(shown, T);
            c.ticks(25);
            if (!opened || !spotNow(c, p, CLOSE[0], CLOSE[1]) || spotNow(c, p, BACK[0], BACK[1])) {
                wrong.add(how + " 뒤 목록이 아님");
                c.run(p::escape);
                c.ticks(40);
                continue;
            }
            pressAt(c, p, CRAFTABLE[0], CRAFTABLE[1]);
            pressAt(c, p, 8, 44);
            if (!spotNow(c, p, BACK[0], BACK[1])) {
                wrong.add(how + " 뒤 상세가 열리지 않음");
            }
            if (how.equals("상세에서 ESC")) {
                pressAt(c, p, START[0], START[1]);
                if (!wb(c, p, "state").equals("running")) {
                    wrong.add("만들기가 시작되지 않음");
                }
            }
            c.run(p::escape);
            if (!c.await(() -> wb(c, p, "state").equals("closed") && !anyScreen(p), 3_000)) {
                wrong.add(how + " 뒤 다시 닫히지 않음");
            }
            c.ticks(40);
        }
        c.check("BS-reopen-" + license, REFS, wrong.isEmpty(), "처음, 상세에서 ESC, 만드는 중 ESC 뒤에 다시 연 화면: 어긋난 것 " + wrong);
    }

    /** 용광로 한 대를 두 사람이 함께 쓴다: 각자의 진행·재료·결과만 바뀌고, 한 사람이 멈추거나 닫아도 다른 사람은 이어진다. */
    private static void shared(Ctx c, Bot first, Bot second, Location furnace) {
        int sets = 10;
        for (var p : List.of(first, second)) {
            supply(c, p, SMELT, sets);
            use(c, p, furnace);
        }
        boolean both = c.await(() -> showing(first, SMELT.menu) && showing(second, SMELT.menu), T);
        c.ticks(25);
        for (var p : List.of(first, second)) {
            pressAt(c, p, CRAFTABLE[0], CRAFTABLE[1]);
            pressAt(c, p, 8, 44);
        }
        pressAt(c, first, START[0], START[1]);
        boolean alone = wb(c, first, "state").equals("running") && !wb(c, second, "state").equals("running");
        pressAt(c, second, START[0], START[1]);
        boolean together = c.await(() -> done(c, first) >= 2 && done(c, second) >= 2, 20_000)
                && wb(c, first, "state").equals("running") && wb(c, second, "state").equals("running");
        c.run(first::escape);
        boolean closed = c.await(() -> wb(c, first, "state").equals("closed"), 3_000);
        int before = done(c, second);
        boolean goesOn = c.await(() -> done(c, second) > before, 10_000);
        pressAt(c, second, START[0], START[1]);
        c.ticks(30);
        var secondBooks = books(c, second, SMELT, sets);
        // 먼저 닫은 사람은 회차 수를 더 읽을 수 없으므로, 얻은 주괴가 쓴 재료를 넘지 않는지만 본다
        int used = sets - c.count(first, "shktown:mining_copper_ore");
        int made = c.count(first, SMELT.outputs.getFirst());
        c.check("BS-furnace-shared", REFS, both && alone && together && closed && goesOn && secondBooks.isEmpty() && made <= used && made + used > 0,
                "함께 열림=" + both + " 한 사람만 시작=" + alone + " 함께 가공=" + together + " 첫 사람 닫음=" + closed + " 둘째는 이어짐=" + goesOn
                        + " 둘째 재료 어긋남=" + secondBooks + " 첫 사람 광석 " + used + "개로 주괴 " + made + "개");
        pressAt(c, second, BACK[0], BACK[1]);
        pressAt(c, second, CLOSE[0], CLOSE[1]);
    }

    /** 용광로가 아닌 작업대는 새 화면으로 쓰는 동안에도 한 사람만 쓴다. */
    private static void oneUser(Ctx c, Bot first, Bot second, Location bench) {
        supply(c, first, RECYCLE, 1);
        use(c, first, bench);
        boolean opened = c.await(() -> showing(first, RECYCLE.menu), T);
        c.run(second::take);
        use(c, second, bench);
        boolean refused = c.await(() -> second.saw("사용 중"), T) && !anyScreenNow(c, second);
        c.run(first::escape);
        c.await(() -> wb(c, first, "state").equals("closed"), 3_000);
        use(c, second, bench);
        boolean next = c.await(() -> showing(second, RECYCLE.menu), T);
        pressAt(c, second, CLOSE[0], CLOSE[1]);
        c.check("BS-one-user", REFS, opened && refused && next, "첫 사람=" + opened + " 둘째 거절=" + refused + " 비운 뒤=" + next);
    }

    /** 자격증을 사고 장착하지 않은 채 작업대를 우클릭하면 화면 대신 장착 방법을 알린다. */
    private static void certificateUnused(Ctx c, Location bench) {
        var p = c.join("bs_unused");
        c.run(() -> p.player().setGameMode(org.bukkit.GameMode.SURVIVAL));
        c.clearInventory(p);
        WorkbenchPhases.purchaseMaterials(c, p);
        c.commandAny(p, "목공 라이센스구매", T, "구매했", "충족하지", "이미");
        boolean bought = c.await(() -> c.count(p, WorkbenchPhases.WOOD_CERT) == 1, T);
        c.run(() -> {
            p.take();
            p.player().getInventory().setHeldItemSlot(4); // 자격증을 손에 들고 누르면 그대로 장착된다
        });
        use(c, p, bench);
        boolean told = c.await(() -> p.saw("우클릭해 장착"), T);
        var said = c.main(p::take);
        var top = c.main(() -> p.player().getOpenInventory().getTopInventory().getType());
        boolean shut = wb(c, p, "state").equals("closed") && !anyScreenNow(c, p) && top != InventoryType.WORKBENCH;
        WorkbenchPhases.useCertificate(c, p, WorkbenchPhases.WOOD_CERT, "장착했", "부족");
        use(c, p, bench);
        boolean opened = c.await(() -> showing(p, WOOD.menu), T);
        c.check("BS-certificate-unused", "프리알파 재검증 65", bought && told && shut && opened,
                "자격증=" + bought + " 안내=" + said + " 화면 없음=" + shut + " 장착한 뒤 열림=" + opened);
        c.command(p, "작업대 닫기", null, 300);
    }

    // ---- 요리

    /** 프라이팬의 목록 화면: 줄, 모두, 닫기, ESC, 쪽, 필터를 누르고 조리대 창으로 돌아오는지와 재료 수를 본다. */
    private static void cookingList(Ctx c) {
        var cook = worker(c, "bs_cook", "cooking");
        c.ticks(20); // 접속 1초 뒤 휴대폰이 들어온다
        c.console("shkworkbench open " + cook.name + " cooking_pan");
        boolean box = c.await(() -> topSize(cook) == 36, T);
        var press = new Presses(c, cook);
        boolean listed = openList(c, cook);
        press.press("즐겨찾기", FAVORITE, () -> wb(c, cook, "filter").equals("favorite"));
        press.press("가능", CRAFTABLE, () -> wb(c, cook, "filter").equals("craftable"));
        press.press("전체", ALL, () -> wb(c, cook, "filter").equals("all"));
        int pages = wbInt(c, cook, "pages");
        if (pages > 1) {
            press.press("다음 쪽", NEXT, () -> wbInt(c, cook, "page") == 2);
            press.press("이전 쪽", PREVIOUS, () -> wbInt(c, cook, "page") == 1);
        }
        press.press("닫기", CLOSE, () -> onBench(cook));
        boolean again = openList(c, cook);
        c.run(cook::escape);
        boolean escaped = c.await(() -> onBench(cook), 3_000) && !wb(c, cook, "state").equals("closed");

        // 재료가 없는 줄: 조리대 창으로 돌아오고 아무것도 생기지 않는다. 잠긴 줄: 목록에 남아 이유를 알린다
        openList(c, cook);
        int shortRow = find(c, cook, "status", "short");
        if (shortRow > 0) {
            press.press("재료 없는 줄", row(shortRow), () -> onBench(cook));
            openList(c, cook);
        }
        int locked = find(c, cook, "status", "locked");
        for (int page = 1; locked == 0 && page < pages; page++) {
            pressAt(c, cook, NEXT[0], NEXT[1]);
            locked = find(c, cook, "status", "locked");
        }
        c.run(cook::take);
        pressAt(c, cook, row(locked)[0], row(locked)[1]);
        c.ticks(10);
        var why = c.main(cook::take);
        boolean stays = locked > 0 && !why.isEmpty() && listing(cook);
        press.press("닫기 2", CLOSE, () -> onBench(cook));

        c.give(cook, CARROT, 4);
        c.give(cook, COAL, 4);
        openList(c, cook);
        press.open("가능", CRAFTABLE);
        int carrot = find(c, cook, "name", "구운 당근");
        press.press("구운 당근 줄", row(carrot), () -> onBench(cook) && c.count(cook, CARROT) == 3 && c.count(cook, COAL) == 3);
        openList(c, cook);
        if (!wb(c, cook, "filter").equals("craftable")) {
            press.open("가능", CRAFTABLE);
        }
        int more = find(c, cook, "name", "구운 당근");
        press.press("구운 당근 모두", new int[] {212, row(more)[1] + 4}, () -> onBench(cook) && c.count(cook, CARROT) == 0 && c.count(cook, COAL) == 0);
        c.command(cook, "작업대 닫기", null, 300);
        c.ticks(10);
        int carrots = c.count(cook, CARROT), coal = c.count(cook, COAL);
        boolean returned = carrots == 4 && coal == 4 && !anyScreenNow(c, cook);

        // 목록을 보는 동안 떠나면 조리대도 닫히고 올린 재료는 돌아온다
        c.console("shkworkbench open " + cook.name + " cooking_pan");
        c.await(() -> onBench(cook), T);
        openList(c, cook);
        press.open("가능", CRAFTABLE);
        press.open("한 회분", row(Math.max(1, find(c, cook, "name", "구운 당근"))));
        openList(c, cook);
        c.run(() -> cook.player().teleport(cook.player().getLocation().add(200, 0, 0)));
        boolean left = c.await(() -> wb(c, cook, "state").equals("closed") && !anyScreen(cook), T);
        c.ticks(10);
        boolean kept = c.count(cook, CARROT) == 4 && c.count(cook, COAL) == 4;
        c.check("BS-cooking-list", COOK_REFS, box && listed && again && escaped && stays && returned && left && kept && press.bad.isEmpty(),
                "창=" + box + " 목록=" + listed + " " + pages + "쪽 누른 단추 " + press.count + "번, 어긋난 것 " + press.bad + " ESC로 창 복귀=" + escaped
                        + " 잠긴 줄 안내=" + why + " 닫은 뒤 당근·석탄=" + carrots + "/" + coal + " 목록에서 떠남=" + left + " 재료 보존=" + kept);
    }

    /** 요리 목록의 별을 눌러 켜면 즐겨찾기 탭에 나오고, 그 탭에서 다시 누르면 빠진다. 별을 눌러도 레시피는 골라지지 않는다. */
    private static void cookingStar(Ctx c) {
        var cook = worker(c, "bs_star", "cooking");
        c.ticks(20);
        c.console("shkworkbench open " + cook.name + " cooking_pan");
        c.await(() -> topSize(cook) == 36, T);
        openList(c, cook);
        var press = new Presses(c, cook);
        press.press("즐겨찾기", FAVORITE, () -> wb(c, cook, "filter").equals("favorite"));
        press.note("처음에는 빈 즐겨찾기", wb(c, cook, "list_1_id").isEmpty());
        press.press("전체", ALL, () -> wb(c, cook, "filter").equals("all"));
        var id = wb(c, cook, "list_2_id");
        press.press("둘째 줄 별 켜기", star(2), () -> wb(c, cook, "list_2_favorite").equals("yes") && listing(cook));
        var said = c.main(cook::take);
        press.press("즐겨찾기 2", FAVORITE, () -> wb(c, cook, "list_1_id").equals(id) && wbInt(c, cook, "list_count") == 1);
        c.run(() -> cook.player().closeInventory());
        c.command(cook, "작업대 닫기", null, 300);
        c.await(() -> wb(c, cook, "state").equals("closed"), T);
        c.console("shkworkbench open " + cook.name + " cooking_pan");
        c.await(() -> topSize(cook) == 36, T);
        openList(c, cook);
        press.press("다시 열고 즐겨찾기", FAVORITE, () -> wb(c, cook, "list_1_id").equals(id));
        press.press("별 끄기", star(1), () -> wb(c, cook, "list_1_id").isEmpty() && listing(cook));
        c.check("BS-cooking-star", COOK_REFS, !id.isEmpty() && press.bad.isEmpty(), "레시피=" + id + " 누른 단추 " + press.count + "번, 어긋난 것 "
                + press.bad + " 안내=" + said);
        pressAt(c, cook, CLOSE[0], CLOSE[1]); // 목록의 닫기는 조리대로 돌아가기다
        c.await(() -> onBench(cook), T);
        c.command(cook, "작업대 닫기", null, 300);
        c.await(() -> wb(c, cook, "state").equals("closed"), T);
    }

    private static int[] star(int row) {
        return new int[] {152, 24 + 24 * row};
    }

    /** 나머지 조리대도 같은 목록 화면으로 열리고 창으로 돌아온다. 믹서기는 한 번 만들어 결과까지 본다. */
    private static void cookingStations(Ctx c) {
        var cook = worker(c, "bs_cook2", "cooking");
        c.ticks(20);
        var bad = new ArrayList<String>();
        for (var station : List.of("cooking_oven", "cooking_pot", "cooking_blender", "cooking_stove")) {
            c.console("shkworkbench open " + cook.name + " " + station);
            boolean box = c.await(() -> onBench(cook) && wb(c, cook, "station").equals(station), T);
            boolean listed = box && openList(c, cook) && !wb(c, cook, "list_1_id").isEmpty();
            boolean back = false;
            if (listed) {
                pressAt(c, cook, CLOSE[0], CLOSE[1]);
                back = c.await(() -> onBench(cook), 3_000);
            }
            if (!box || !listed || !back) {
                bad.add(station + ": 창=" + box + " 목록=" + listed + " 복귀=" + back);
            }
            c.command(cook, "작업대 닫기", null, 300);
            c.await(() -> wb(c, cook, "state").equals("closed"), T);
        }
        var tomato = "shktown:farming_tomato";
        var water = "shktown:facility_water";
        c.give(cook, tomato, 2);
        c.give(cook, water, 1);
        c.console("shkworkbench open " + cook.name + " cooking_blender");
        c.await(() -> onBench(cook), T);
        openList(c, cook);
        pressAt(c, cook, CRAFTABLE[0], CRAFTABLE[1]);
        int row = find(c, cook, "name", "토마토 주스");
        pressAt(c, cook, row(row)[0], row(row)[1]);
        boolean filled = c.await(() -> onBench(cook) && c.count(cook, tomato) == 0, 3_000);
        var succeeded = new java.util.concurrent.atomic.AtomicBoolean();
        boolean ended = c.await(() -> {
            succeeded.set(title(cook).contains("성공"));
            return succeeded.get() || title(cook).contains("실패");
        }, 30_000);
        c.command(cook, "작업대 닫기", null, 300);
        c.ticks(10);
        boolean success = succeeded.get();
        int juice = c.count(cook, "shktown:cooking_tomato_juice"), tomatoes = c.count(cook, tomato);
        c.check("BS-cooking-stations", COOK_REFS, bad.isEmpty() && row > 0 && filled && ended && (success ? juice == 1 && tomatoes == 0 : juice == 0),
                "어긋난 조리대=" + bad + " 믹서기: 올림=" + filled + " 결과 표시=" + ended + "(" + (success ? "성공" : "실패") + ") 주스=" + juice
                        + " 남은 토마토=" + tomatoes);
    }

    /** 안내가 와도 조리대 배경 그림과 진행 막대가 남고, 한 회분이 끝나면 결과가 멈춘 이유보다 먼저 보인다. 틱마다 제목을 적어 센다. */
    private static void cookingNotice(Ctx c) {
        var cook = worker(c, "bs_notice", "cooking");
        c.ticks(20);
        c.give(cook, "shktown:farming_tomato", 2);
        c.give(cook, "shktown:facility_water", 1);
        c.console("shkworkbench open " + cook.name + " cooking_blender");
        c.await(() -> onBench(cook), T);
        openList(c, cook);
        pressAt(c, cook, CRAFTABLE[0], CRAFTABLE[1]);
        int row = find(c, cook, "name", "토마토 주스");
        pressAt(c, cook, row(row)[0], row(row)[1]);
        c.await(() -> onBench(cook) && wb(c, cook, "state").equals("running"), T);
        var titles = new ArrayList<String>();
        var recorder = c.main(() -> org.bukkit.Bukkit.getScheduler().runTaskTimer(c.plugin, () -> titles.add(title(cook)), 1L, 1L));
        c.ticks(30);
        c.command(cook, "작업대 레시피 없는요리", null, 300);
        c.await(() -> titles.stream().anyMatch(title -> title.contains("멈췄습니다")), 30_000);
        c.ticks(60);
        c.run(recorder::cancel);
        c.command(cook, "작업대 닫기", null, 300);

        long bare = titles.stream().filter(title -> !title.contains("<image:shktown:gui/cooking_base_blender>")).count();
        var during = titles.stream().filter(title -> title.contains("없는요리") || title.contains("만들 수 없는")).toList();
        long withBar = during.stream().filter(title -> title.contains("cooking_bar_")).count();
        int stopped = first(titles, "멈췄습니다");
        int result = Math.max(first(titles, "성공"), first(titles, "실패"));
        long resultTicks = titles.stream().filter(title -> title.contains("성공") || title.contains("실패")).count();
        long stoppedTicks = titles.stream().filter(title -> title.contains("멈췄습니다")).count();
        c.check("BS-cooking-notice", COOK_REFS, row > 0 && bare == 0 && during.size() >= 35 && withBar == during.size()
                        && result >= 0 && result < stopped && resultTicks >= 55 && stoppedTicks >= 35 && !titles.getLast().contains("멈췄습니다"),
                "적은 틱=" + titles.size() + " 배경 없는 틱=" + bare + " 요리 중 안내 틱=" + during.size() + "(막대 있음 " + withBar + ") 결과 틱="
                        + resultTicks + " 멈춘 이유 틱=" + stoppedTicks + " 결과가 먼저=" + (result < stopped) + " 안내 제목="
                        + (during.isEmpty() ? "없음" : during.getFirst()) + " 마지막 제목=" + titles.getLast());
    }

    private static int first(List<String> titles, String word) {
        for (int i = 0; i < titles.size(); i++) {
            if (titles.get(i).contains(word)) {
                return i;
            }
        }
        return -1;
    }

    static boolean openList(Ctx c, Bot cook) {
        c.ticks(3);
        EquipmentPhases.click(c, cook, 8, ClickType.LEFT);
        boolean shown = c.await(() -> listing(cook), T);
        c.ticks(10);
        return shown;
    }

    private static boolean listing(Bot bot) {
        return showing(bot, "shk-workbench-cooking");
    }

    private static boolean onBench(Bot bot) {
        return topSize(bot) == 36 && !anyScreen(bot);
    }

    private static String title(Bot bot) {
        return org.bukkit.ChatColor.stripColor(bot.player().getOpenInventory().getTitle());
    }

    // ---- 공통

    private static int[] row(int row) {
        return new int[] {8, 20 + row * 24};
    }

    /** 보이는 목록에서 값이 맞는 줄. 없으면 0. */
    private static int find(Ctx c, Bot p, String field, String value) {
        for (int row = 1; row <= 6; row++) {
            if (wb(c, p, "list_" + row + "_" + field).equals(value)) {
                return row;
            }
        }
        return 0;
    }

    private static boolean showing(Bot p, String menu) {
        var player = p.player();
        var scene = player == null ? null : Glyphwork.get().openScene(player);
        return scene != null && (scene.id().equals("menu:" + menu) || scene.id().startsWith("menu:" + menu + "-"));
    }

    private static boolean anyScreen(Bot p) {
        return p.player() != null && Glyphwork.get().openScene(p.player()) != null;
    }

    private static boolean anyScreenNow(Ctx c, Bot p) {
        return c.main(() -> anyScreen(p));
    }

    private static int done(Ctx c, Bot p) {
        return wbInt(c, p, "produced") + wbInt(c, p, "failed");
    }

    private static void supply(Ctx c, Bot p, Bench bench, int sets) {
        c.clearInventory(p);
        bench.inputs.forEach((id, count) -> c.give(p, id, count * sets));
        c.setBalance(p, MONEY);
    }

    private static Map<String, Integer> held(Ctx c, Bot p, Bench bench) {
        var held = new LinkedHashMap<String, Integer>();
        bench.inputs.keySet().forEach(id -> held.put(id, c.count(p, id)));
        return held;
    }

    /** 가공을 멈춘 뒤 회차 수와 재료·결과·이용료를 맞춰 본다. 실패는 재료의 일부만 잃으므로 한 회분을 넘지 않는지 본다. */
    private static List<String> books(Ctx c, Bot p, Bench bench, int sets) {
        var wrong = new ArrayList<String>();
        int produced = wbInt(c, p, "produced"), done = done(c, p);
        bench.inputs.forEach((id, count) -> {
            int used = count * sets - c.count(p, id);
            int least = (bench.exact ? done : produced) * count;
            if (used < least || used > done * count) {
                wrong.add(id + " " + used + "개 씀");
            }
        });
        // 재활용은 회차마다 두 물건을 따로 추첨한다. 성공한 회차에는 적어도 하나, 많아야 하나씩 나온다
        var made = bench.outputs.stream().mapToInt(id -> c.count(p, id)).toArray();
        if (java.util.Arrays.stream(made).sum() < produced || java.util.Arrays.stream(made).anyMatch(count -> count > produced)) {
            wrong.add("결과물 " + java.util.Arrays.toString(made) + "개, 성공 " + produced);
        }
        double paid = MONEY - c.balance(p);
        if (paid != done * bench.fee) {
            wrong.add("이용료 " + paid);
        }
        if (!wrong.isEmpty()) {
            wrong.add("성공 " + produced + " 전체 " + done);
        }
        return wrong;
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
        void press(String name, int[] at, BooleanSupplier after) {
            boolean already = after.getAsBoolean();
            open(name, at);
            if (already || !c.await(after, 3_000)) {
                bad.add(name + ": " + (already ? "누르기 전부터 그 상태" : "상태가 바뀌지 않음") + ", 안내=" + c.main(() -> List.copyOf(bot.take())));
            }
            c.ticks(5);
        }

        void open(String name, int[] at) {
            c.run(bot::take);
            count++;
            try {
                pressAt(c, bot, at[0], at[1]);
            } catch (RuntimeException none) {
                bad.add(name + ": " + none.getMessage());
            }
            if (bot.saw("/작업대 [")) {
                bad.add(name + ": 사용법 안내가 나옴");
            }
        }

        void note(String name, boolean right) {
            if (!right) {
                bad.add(name + ": 안내=" + c.main(() -> List.copyOf(bot.take())));
            }
        }
    }
}
