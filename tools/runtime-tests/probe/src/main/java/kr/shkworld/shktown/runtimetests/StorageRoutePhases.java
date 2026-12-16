package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.Phases.T;
import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.LOG_E;

import java.util.ArrayList;
import java.util.List;
import net.momirealms.craftengine.bukkit.api.CraftEngineItems;
import org.bukkit.Material;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/**
 * 개인 창고 (창고지기, `/shkstorage`) 시연 경로 검증. 비OP 한 계정이 장소 창고를 열고 물건을 옮겨 닫은 뒤 다시 열고,
 * 열린 채 퇴장·재접속하고, 열려 있는 동안 열이 늘어나도 내용이 그대로인지 본다.
 * 해금·확장은 운영진 명령(`shkstorage grant`)으로 준비한다: 크레딧 결제 확장은 단위 테스트(StorageExpansion)가 다룬다.
 * NPC 우클릭·실제 클릭 화면은 검증하지 않는다 (창고 화면은 인벤토리를 직접 조작한다).
 */
final class StorageRoutePhases {
    static final String REFS = "storage 개인 창고 (시연 경로)";
    private static final String SITE = "plaza";

    private StorageRoutePhases() {}

    static String run(Ctx c) {
        c.scenario("ROUTE-storage-flow", REFS, () -> flow(c));
        return "stop";
    }

    private static long rows(Ctx c, Bot p, String site) {
        return c.coreScalar("SELECT COALESCE(MAX(row_count), 0) FROM storage_boxes WHERE player_uuid = ? AND site_id = ?",
                p.id.toString(), site);
    }

    private static long revision(Ctx c, Bot p) {
        return c.coreScalar("SELECT COALESCE(MAX(revision), -1) FROM storage_boxes WHERE player_uuid = ? AND site_id = ?",
                p.id.toString(), SITE);
    }

    private static int topSize(Ctx c, Bot p) {
        return c.main(() -> p.player().getOpenInventory().getTopInventory().getSize());
    }

    private static boolean awaitOpen(Ctx c, Bot p, int size) {
        return c.await(() -> topSize(c, p) == size, T);
    }

    /** 열려 있는 화면의 내용: {@code 아이템=수량} 합계 (슬롯 위치는 보지 않는다). */
    private static String contents(Ctx c, Bot p) {
        return c.main(() -> describe(p.player().getOpenInventory().getTopInventory()));
    }

    private static String describe(Inventory inventory) {
        var totals = new java.util.TreeMap<String, Integer>();
        for (var stack : inventory.getContents()) {
            if (stack != null && !stack.isEmpty()) {
                var key = CraftEngineItems.getCustomItemId(stack);
                totals.merge(key == null ? stack.getType().name() : key.toString(), stack.getAmount(), Integer::sum);
            }
        }
        return totals.toString();
    }

    /** 가방의 해당 아이템을 모두 열린 창고의 빈 칸으로 옮긴다. 옮기지 못한 수를 돌려준다. */
    private static int moveToStorage(Ctx c, Bot p, String id) {
        return c.main(() -> {
            var top = p.player().getOpenInventory().getTopInventory();
            var bag = p.player().getInventory();
            int left = 0;
            for (int slot = 0; slot < bag.getStorageContents().length; slot++) {
                var stack = bag.getItem(slot);
                if (stack == null || stack.isEmpty()) {
                    continue;
                }
                var key = CraftEngineItems.getCustomItemId(stack);
                if (!(key == null ? stack.getType().name() : key.toString()).equals(id)) {
                    continue;
                }
                var rest = top.addItem(stack.clone());
                bag.setItem(slot, null);
                left += rest.values().stream().mapToInt(ItemStack::getAmount).sum();
            }
            return left;
        });
    }

    private static void flow(Ctx c) {
        var p = c.join("st_route");
        c.clearInventory(p);
        c.console("shkstorage grant " + p.name + " " + SITE + " 2");
        boolean unlocked = c.await(() -> rows(c, p, SITE) == 2, T);
        c.check("ROUTE-storage-unlock", REFS, unlocked, "광장 열=" + rows(c, p, SITE) + " (기대 2, 운영진 해금 준비)");

        // 해금하지 않은 장소는 창고 대신 해금 화면으로 가며 행을 만들지 않는다.
        c.console("shkstorage open " + p.name + " mine");
        c.sleep(2_000);
        c.run(() -> p.player().closeInventory());
        c.check("ROUTE-storage-locked", REFS, rows(c, p, "mine") == 0 && c.main(() -> p.player().getOpenInventory().getTopInventory().getSize()) != 18,
                "광산 행=" + rows(c, p, "mine") + " (미해금 장소는 열리지 않음)");

        c.give(p, LOG_E, 20);
        c.run(() -> p.player().getInventory().addItem(new ItemStack(Material.DIAMOND, 3)));

        // 열고 → 옮기고 → 닫기 → DB 저장
        c.console("shkstorage open " + p.name + " " + SITE);
        boolean opened = awaitOpen(c, p, 18);
        int left = opened ? moveToStorage(c, p, LOG_E) + moveToStorage(c, p, "DIAMOND") : -1;
        var during = opened ? contents(c, p) : "";
        c.run(() -> p.player().closeInventory());
        boolean saved = c.await(() -> c.coreScalar("SELECT COALESCE(LENGTH(contents), 0) FROM storage_boxes "
                + "WHERE player_uuid = ? AND site_id = ?", p.id.toString(), SITE) > 0, T);
        int bagLog = c.count(p, LOG_E);
        int bagDiamond = c.main(() -> count(p.player().getInventory().getStorageContents(), Material.DIAMOND));
        c.check("ROUTE-storage-store", REFS, opened && left == 0 && saved && bagLog == 0 && bagDiamond == 0
                        && during.contains(LOG_E + "=20") && during.contains("DIAMOND=3"),
                "열림=" + opened + " 못옮김=" + left + " 창고=" + during + " 저장=" + saved + " 가방=log " + bagLog + "·다이아 " + bagDiamond);

        // 다시 열면 DB에서 같은 내용 (복제·유실 없음)
        c.console("shkstorage open " + p.name + " " + SITE);
        boolean reopened = awaitOpen(c, p, 18);
        var again = reopened ? contents(c, p) : "";
        c.check("ROUTE-storage-reopen", REFS, reopened && again.contains(LOG_E + "=20") && again.contains("DIAMOND=3"),
                "다시 열림=" + reopened + " 내용=" + again);

        // 열린 채 퇴장: 닫힘 저장이 돌고 재접속 후 내용이 유지된다
        long before = revision(c, p);
        c.run(() -> p.player().getOpenInventory().getTopInventory().addItem(new ItemStack(Material.DIAMOND, 2)));
        c.run(p::quit);
        boolean flushed = c.await(() -> revision(c, p) > before, T);
        var q = c.join("st_route");
        c.console("shkstorage open " + q.name + " " + SITE);
        boolean back = awaitOpen(c, q, 18);
        var afterQuit = back ? contents(c, q) : "";
        c.check("ROUTE-storage-quit-open", REFS, flushed && back && afterQuit.contains(LOG_E + "=20") && afterQuit.contains("DIAMOND=5"),
                "저장 반영=" + flushed + " (revision " + before + "→" + revision(c, q) + ") 재접속 내용=" + afterQuit);

        // 열려 있는 동안 열이 늘면 화면이 닫히고 새 크기로 열리며 내용은 그대로
        c.console("shkstorage grant " + q.name + " " + SITE + " 4");
        boolean grown = c.await(() -> rows(c, q, SITE) == 4, T);
        boolean closed = c.await(() -> topSize(c, q) != 18, T);
        c.console("shkstorage open " + q.name + " " + SITE);
        boolean wide = awaitOpen(c, q, 36);
        var afterGrow = wide ? contents(c, q) : "";
        c.check("ROUTE-storage-expand", REFS, grown && closed && wide && afterGrow.contains(LOG_E + "=20") && afterGrow.contains("DIAMOND=5"),
                "열=" + rows(c, q, SITE) + " 열린 화면 닫힘=" + closed + " 새 크기 열림=" + wide + " 내용=" + afterGrow);
        c.run(() -> q.player().closeInventory());

        // 다른 계정에는 보이지 않는다
        var other = c.join("st_other");
        c.console("shkstorage open " + other.name + " " + SITE);
        c.sleep(2_000);
        boolean noRow = rows(c, other, SITE) == 0;
        int otherSize = c.main(() -> other.player().getOpenInventory().getTopInventory().getSize());
        c.run(() -> other.player().closeInventory());
        var log = c.serverLog();
        c.check("ROUTE-storage-isolation", REFS, noRow && otherSize != 18 && otherSize != 36
                        && !log.contains("창고 저장 실패") && !log.contains("창고 내용을 읽지"),
                "다른 계정 행 없음=" + noRow + " 열린 크기=" + otherSize + " 저장 실패 로그=" + log.contains("창고 저장 실패"));
    }

    private static int count(ItemStack[] stacks, Material type) {
        int total = 0;
        for (var stack : stacks) {
            if (stack != null && stack.getType() == type) {
                total += stack.getAmount();
            }
        }
        return total;
    }
}
