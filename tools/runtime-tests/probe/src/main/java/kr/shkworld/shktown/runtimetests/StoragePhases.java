package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.Phases.T;
import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.LOG_E;

import net.momirealms.craftengine.bukkit.api.CraftEngineItems;
import org.bukkit.Bukkit;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;

/**
 * 창고 종료 안전 (QA S-1 ②③). 창고를 열고 가방의 원목 10개를 창고로 옮긴 직후(저장 예약 10틱 전) 서버를 끈다.
 * <ul>
 *   <li>{@code storage-stop} → 정상 종료(onDisable의 동기 저장). {@code after-storage-stop}: 창고 + 가방 = 10.</li>
 *   <li>{@code storage-crash} → 저장 없이 즉시 종료. {@code after-storage-crash}: 창고 + 가방 ≤ 10 (복제 없음).
 *       마지막 저장 이후 이동은 유실될 수 있다는 것이 문서화된 한계다.</li>
 * </ul>
 */
final class StoragePhases {
    private static final String REFS = "storage.md 창고 세션, QA S-1";
    private static final String STOP_BOT = "st_stop";
    private static final String CRASH_BOT = "st_crash";

    private StoragePhases() {}

    static String run(Ctx c) throws Exception {
        return switch (c.phase) {
            case "storage-stop" -> prepare(c, STOP_BOT, "stop");
            case "after-storage-stop" -> after(c, STOP_BOT, true);
            case "storage-crash" -> prepare(c, CRASH_BOT, "halt");
            case "after-storage-crash" -> after(c, CRASH_BOT, false);
            default -> throw new IllegalArgumentException("알 수 없는 단계: " + c.phase);
        };
    }

    private static String prepare(Ctx c, String name, String ending) {
        var p = c.join(name);
        c.clearInventory(p);
        String uid = p.id.toString();
        c.console("shkstorage grant " + name + " plaza 1");
        boolean granted = c.await(() -> c.coreScalar(
                "SELECT COUNT(*) FROM storage_boxes WHERE player_uuid = ? AND site_id = 'plaza'", uid) == 1, T);
        c.run(() -> p.player().getInventory().setItem(0, Ctx.item(LOG_E, 10)));
        // 옮기기 전 가방(원목 10)을 저장해 둔다: 크래시 뒤에도 "가방 10 + 창고 0" 또는 "가방 0 + 창고 10"만 정상이다
        c.run(() -> p.player().saveData());
        c.console("shkstorage open " + name + " plaza");
        boolean opened = c.await(() -> c.main(() -> p.player().getOpenInventory().getTopInventory().getSize() == 9), T);
        // 같은 틱에 가방 → 창고로 옮기고 클릭 이벤트를 알린다 (저장은 10틱 뒤로 예약된다)
        c.run(() -> {
            var view = p.player().getOpenInventory();
            view.getTopInventory().setItem(0, p.player().getInventory().getItem(0));
            p.player().getInventory().setItem(0, null);
            Bukkit.getPluginManager().callEvent(new InventoryClickEvent(view, InventoryType.SlotType.CONTAINER, 0,
                    ClickType.LEFT, InventoryAction.PLACE_ALL));
        });
        c.check("ST-" + ending + "-setup", REFS, granted && opened, "지급=" + granted + " 열림=" + opened);
        return ending; // 저장 예약(10틱)보다 먼저 서버가 꺼진다
    }

    private static String after(Ctx c, String name, boolean exact) {
        var p = c.join(name);
        c.console("shkstorage open " + name + " plaza");
        boolean opened = c.await(() -> c.main(() -> p.player().getOpenInventory().getTopInventory().getSize() == 9), T);
        int inBox = c.main(() -> {
            int total = 0;
            for (var stack : p.player().getOpenInventory().getTopInventory().getContents()) {
                if (stack != null && !stack.isEmpty()) {
                    var key = CraftEngineItems.getCustomItemId(stack);
                    if (key != null && key.toString().equals(LOG_E)) {
                        total += stack.getAmount();
                    }
                }
            }
            return total;
        });
        int inBag = c.count(p, LOG_E);
        int sum = inBox + inBag;
        String id = exact ? "ST-after-stop-sum" : "ST-after-crash-no-dupe";
        String what = exact ? "정상 종료 뒤 창고+가방 = 10 (동기 저장)" : "크래시 뒤 창고+가방 ≤ 10 (복제 없음)";
        c.check(id, REFS + " " + what, opened && (exact ? sum == 10 : sum <= 10),
                "열림=" + opened + " 창고 " + inBox + " + 가방 " + inBag + " = " + sum);
        c.run(() -> p.player().closeInventory());
        return "stop";
    }
}
