package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.Phases.T;
import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.*;

import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;

/** 창이 열려 있을 때 온 안내를 창 제목에 보여 주는 기능 (workbench 단계). */
final class NoticePhases {
    private static final String REFS = "개발자 요청 2026-12-23 창 안 안내";

    private NoticePhases() {}

    static void run(Ctx c) {
        resetBots(c, "notice");
        var p = c.join("notice");
        c.run(() -> p.player().setGameMode(GameMode.SURVIVAL));
        c.await(() -> p.saw("스마트폰을 받았"), T); // 첫 접속 지급 안내가 시험과 섞이지 않게 한다

        c.scenario("NOTICE-store", REFS, () -> {
            c.clearInventory(p);
            c.run(() -> {
                p.player().getInventory().setItem(0, Ctx.item(LOG_E, 5));
                p.player().getInventory().setItem(1, new ItemStack(Material.DIAMOND, 3));
            });
            c.console("shkstore sell " + p.name);
            c.await(() -> title(c, p).contains("편의점 판매"), T);
            var original = title(c, p);
            click(c, p, 36, ClickType.LEFT, InventoryAction.PICKUP_ALL, -1);
            click(c, p, 4, ClickType.LEFT, InventoryAction.PICKUP_ALL, -1);
            hold(c, p);
            var before = items(c, p);
            var shown = watch(c, p, original);
            c.check("NOTICE-store", "편의점에서 팔면 결과가 창 제목에 나오고 원래 제목으로 돌아온다. 소지품과 커서는 그대로다",
                    shown.size() == 2 && shown.getFirst().contains("5개를 팔고") && shown.getLast().equals(original)
                            && before.equals(items(c, p)) && c.count(p, LOG_E) == 0,
                    shown + " 아이템 유지=" + before.equals(items(c, p)));
            close(c, p);
        });

        c.scenario("NOTICE-gift", REFS, () -> {
            c.clearInventory(p);
            c.console("shkgift give " + p.name + " " + LOG_E + " 3 0 notice-a");
            c.console("shkgift give " + p.name + " " + LOG_E + " 4 0 notice-b");
            c.await(() -> c.coreScalar("SELECT COUNT(*) FROM gift_boxes WHERE target_uuid = ?", p.id.toString()) == 2, T);
            c.run(() -> p.player().performCommand("선물함"));
            c.await(() -> title(c, p).contains("(2개)"), T);
            click(c, p, 0, ClickType.LEFT, InventoryAction.PICKUP_ALL, -1);
            boolean shown = c.await(() -> title(c, p).contains("받았"), T);
            var notice = title(c, p);
            boolean back = c.await(() -> title(c, p).contains("선물함 (1개)"), T);
            int logs = c.count(p, LOG_E);
            c.check("NOTICE-gift", "선물을 받고 다시 열린 창의 제목에 안내가 나오고 원래 제목으로 돌아온다", shown && back && (logs == 3 || logs == 4),
                    "안내=" + notice + " 뒤=" + title(c, p) + " 받은 원목=" + logs);
            close(c, p);
        });

        c.scenario("NOTICE-look", REFS, () -> {
            c.run(() -> p.player().performCommand("장비 외형"));
            c.await(() -> title(c, p).contains("외형"), T);
            var original = title(c, p);
            c.run(() -> p.player().performCommand("작업대 시작"));
            c.ticks(10);
            c.check("NOTICE-look", "배경 그림이 있는 외형 장비창의 제목은 바뀌지 않는다",
                    original.contains("외형") && title(c, p).equals(original), original + " → " + title(c, p));
            close(c, p);
        });
    }

    /** 작업대 창을 열어 둔 봇으로 본다 (BenchPlacePhases). */
    static void bench(Ctx c, Bot a) {
        c.await(() -> title(c, a).contains("재활용 작업대"), 15_000); // 앞 시험의 안내가 끝난 뒤 시작한다
        var original = title(c, a);
        hold(c, a);
        var before = items(c, a);
        c.run(() -> a.player().performCommand("작업대 레시피 notice_unknown"));
        var shown = watch(c, a, original);
        var text = String.join(" ", shown.subList(0, Math.max(0, shown.size() - 1)));
        c.check("NOTICE-bench", "긴 안내는 쪽을 나눠 작업대 제목에 차례로 나오고 원래 제목으로 돌아온다. 창 안과 커서의 아이템은 그대로다",
                shown.size() >= 3 && text.contains("만들 수 없는") && text.contains("notice_unknown") && shown.getLast().equals(original)
                        && before.equals(items(c, a)),
                shown + " 아이템 유지=" + before.equals(items(c, a)));
        c.run(() -> {
            a.player().getOpenInventory().setCursor(null);
            a.take();
            a.player().performCommand("작업대 레시피 notice_unknown");
        });
        c.ticks(10);
        boolean quiet = c.main(() -> a.chat.isEmpty());
        close(c, a);
        c.ticks(60);
        var left = c.main(() -> List.copyOf(a.chat));
        c.check("NOTICE-unread", "다 넘기기 전에 창을 닫으면 못 본 안내가 채팅에 한 번 남는다. 창이 열려 있는 동안에는 채팅에 오지 않는다",
                quiet && left.stream().filter(line -> line.contains("notice_unknown")).count() == 1, "닫기 전 채팅 없음=" + quiet + " 닫은 뒤=" + left);
    }

    /** 제목이 바뀌는 차례. 원래 제목으로 돌아오거나 15초가 지나면 끝난다. */
    private static List<String> watch(Ctx c, Bot bot, String original) {
        var shown = new ArrayList<String>();
        for (int i = 0; i < 100; i++) {
            var now = title(c, bot);
            if (shown.isEmpty() ? !now.equals(original) : !now.equals(shown.getLast())) {
                shown.add(now);
            }
            if (!shown.isEmpty() && now.equals(original)) {
                break;
            }
            c.ticks(3);
        }
        return shown;
    }

    @SuppressWarnings("deprecation")
    private static String title(Ctx c, Bot bot) {
        return c.main(() -> org.bukkit.ChatColor.stripColor(bot.player().getOpenInventory().getTitle()));
    }

    /** 커서에 아이템을 든 채 안내가 오는 경우를 만든다. */
    private static void hold(Ctx c, Bot bot) {
        c.run(() -> bot.player().getOpenInventory().setCursor(new ItemStack(Material.STONE, 3)));
    }

    private static List<String> items(Ctx c, Bot bot) {
        return c.main(() -> {
            var view = bot.player().getOpenInventory();
            var list = new ArrayList<String>();
            list.add(String.valueOf(view.getCursor()));
            for (var item : view.getTopInventory().getContents()) {
                list.add(String.valueOf(item));
            }
            for (var item : bot.player().getInventory().getContents()) {
                list.add(String.valueOf(item));
            }
            return list;
        });
    }

    private static void close(Ctx c, Bot bot) {
        c.run(() -> {
            bot.player().getOpenInventory().setCursor(null);
            bot.player().closeInventory();
        });
        c.ticks(5);
    }
}
