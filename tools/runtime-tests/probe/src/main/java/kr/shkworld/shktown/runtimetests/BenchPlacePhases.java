package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.Phases.T;
import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.*;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.event.inventory.InventoryType;

/**
 * 맵에 놓은 작업대 (workbench 단계). 개발자가 하는 대로 원래 화면이 있는 블록을 놓고 {@code /shkmap setblock}으로 등록한다.
 * run.ps1은 workbench.yml의 blocks에 {@code {ref: wb_recycling_bench}}와 {@code {ref: wb_smelting_furnace}}만 적는다.
 */
final class BenchPlacePhases {
    private static final String REFS = "재활용·제작 기획서 작업대 1대당 1명, workbench.md";

    private BenchPlacePhases() {}

    static void run(Ctx c) {
        resetBots(c, "bench_a", "bench_b", "bench_c");
        var admin = c.join("bench_admin", "shktown.mapsetup", "shktown.admin");
        var a = worker(c, "bench_a", "recycling");
        var b = worker(c, "bench_b", "recycling");
        var smith = worker(c, "bench_c", "smelting");
        var world = c.main(() -> admin.player().getWorld());
        var first = place(c, admin, "wb_recycling_bench", TransitProbe.ground(c, world, 40.5, 40.5), Material.CRAFTING_TABLE);
        var second = place(c, admin, "wb_recycling_bench_2", TransitProbe.ground(c, world, 43.5, 40.5), Material.CRAFTING_TABLE);
        var furnace = place(c, admin, "wb_smelting_furnace", TransitProbe.ground(c, world, 46.5, 40.5), Material.FURNACE);

        c.scenario("BENCH-per-block", REFS, () -> {
            use(c, a, first);
            boolean one = opened(c, a);
            c.run(b::take);
            use(c, b, first);
            boolean refused = c.await(() -> b.saw("사용 중"), T) && wb(c, b, "state").equals("closed");
            use(c, b, second);
            boolean two = opened(c, b) && opened(c, a);
            c.check("BENCH-per-block", "작업대 두 대를 두 명이 동시에 쓰고, 한 대에 온 두 번째 사람은 거절된다", one && refused && two,
                    "첫 사람=" + one + " 같은 작업대 거절=" + refused + " 다른 작업대=" + two);
            c.command(a, "작업대 닫기", null, 300);
            c.command(b, "작업대 닫기", null, 300);
            use(c, b, first);
            c.check("BENCH-free", "앞사람이 닫으면 그 작업대를 쓸 수 있다", opened(c, b), "");
            c.command(b, "작업대 닫기", null, 300);
        });

        c.scenario("MENU-click", "상자 메뉴 클릭 소리", () -> {
            use(c, a, first);
            opened(c, a);
            c.ticks(10);
            int size = c.main(() -> a.player().getOpenInventory().getTopInventory().getSize());
            int pane = slot(c, a, size, true), button = slot(c, a, size, false);
            int background = clicks(c, a, pane), bag = clicks(c, a, size), pressed = clicks(c, a, button);
            c.check("MENU-click", "단추를 누르면 클릭 소리가 한 번 나고, 배경 유리판과 내 소지품 칸에서는 나지 않는다",
                    pane >= 0 && button >= 0 && background == 0 && bag == 0 && pressed == 1,
                    "유리판(" + pane + ")=" + background + " 소지품=" + bag + " 단추(" + button + ")=" + pressed);
            c.command(a, "작업대 닫기", null, 300);
        });

        c.scenario("NOTICE-bench", "창 안 안내", () -> {
            use(c, a, first);
            opened(c, a);
            c.ticks(10);
            NoticePhases.bench(c, a);
            c.command(a, "작업대 닫기", null, 300);
        });

        c.scenario("BENCH-vanilla", REFS, () -> {
            c.run(() -> smith.player().setSneaking(true));
            use(c, smith, furnace);
            c.ticks(10);
            var sneaking = c.main(() -> smith.player().getOpenInventory().getTopInventory().getType());
            boolean closed = wb(c, smith, "state").equals("closed");
            c.run(() -> smith.player().setSneaking(false));
            use(c, smith, furnace);
            boolean ours = opened(c, smith);
            var type = c.main(() -> smith.player().getOpenInventory().getTopInventory().getType());
            c.check("BENCH-vanilla", "등록한 화로는 우클릭하면 작업대 화면이 열리고, 웅크려도 화로 화면은 열리지 않는다",
                    sneaking != InventoryType.FURNACE && closed && ours && type != InventoryType.FURNACE,
                    "웅크림=" + sneaking + " 작업대=" + ours + " 화면=" + type);
            c.command(smith, "작업대 닫기", null, 300);
        });

        c.scenario("BENCH-delete", REFS, () -> {
            c.run(() -> admin.player().teleport(second.clone().add(0, 0, 1.5)));
            var base = c.commandAny(admin, "shkmap delete wb_recycling_bench " + Ctx.ADMIN_REASON, 5_000, "지웠습니다", "지우지 않았습니다");
            var numbered = c.commandAny(admin, "shkmap delete wb_recycling_bench_2 " + Ctx.ADMIN_REASON, 5_000, "지웠습니다", "지우지 않았습니다");
            c.ticks(20);
            use(c, b, second);
            c.ticks(20);
            boolean gone = wb(c, b, "state").equals("closed");
            use(c, a, first);
            boolean stays = opened(c, a);
            c.command(a, "작업대 닫기", null, 300);
            c.check("BENCH-delete", "번호를 붙인 지점은 지울 수 있고, 설정에 적힌 지점은 지워지지 않는다",
                    Ctx.has(base, "지우지 않았습니다") && Ctx.has(numbered, "지웠습니다") && gone && stays,
                    base + " / " + numbered + " 지운 작업대 닫힘=" + gone + " 남은 작업대=" + stays);
        });
    }

    private static Bot worker(Ctx c, String name, String license) {
        var bot = c.join(name);
        c.run(() -> bot.player().setGameMode(GameMode.SURVIVAL));
        c.console("shkpro grant " + name + " " + license + " " + Ctx.ADMIN_REASON);
        c.await(() -> owned(c, bot, license) == 1, T);
        c.console("shkpro equip " + name + " " + license + " " + Ctx.ADMIN_REASON);
        c.await(() -> active(c, bot, license) == 1, T);
        c.clearInventory(bot);
        return bot;
    }

    private static Location place(Ctx c, Bot admin, String id, Location at, Material type) {
        c.run(() -> at.getBlock().setType(type));
        TransitProbe.registerBlock(c, admin, id, at.clone().add(0, 1, 0));
        return at;
    }

    private static void use(Ctx c, Bot bot, Location bench) {
        c.run(() -> bot.player().teleport(bench.clone().add(0, 0, 1.5)));
        TransitProbe.useBlock(c, bot, bench.clone().add(0, 1, 0));
    }

    private static int slot(Ctx c, Bot bot, int size, boolean pane) {
        return c.main(() -> {
            for (int slot = 0; slot < size; slot++) {
                var item = bot.player().getOpenInventory().getTopInventory().getItem(slot);
                if (item != null && !item.isEmpty() && item.getType().name().endsWith("GLASS_PANE") == pane) {
                    return slot;
                }
            }
            return -1;
        });
    }

    private static int clicks(Ctx c, Bot bot, int raw) {
        c.ticks(3);
        bot.sounds.clear();
        EquipmentPhases.click(c, bot, raw, org.bukkit.event.inventory.ClickType.LEFT);
        c.ticks(5);
        return (int) bot.sounds.stream().filter("minecraft:ui.button.click"::equals).count();
    }

    private static boolean opened(Ctx c, Bot bot) {
        return c.await(() -> !wb(c, bot, "state").equals("closed"), T);
    }
}
