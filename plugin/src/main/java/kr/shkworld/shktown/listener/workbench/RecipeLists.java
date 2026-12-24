package kr.shkworld.shktown.listener.workbench;

import kr.shkworld.shktown.core.workbench.StopReason;
import kr.shkworld.shktown.core.workbench.WorkbenchStatus;
import kr.shkworld.shktown.service.workbench.RecipeList;
import kr.shkworld.shktown.service.workbench.WorkbenchSession;
import org.bukkit.entity.Player;

import java.util.UUID;

/**
 * 조리대의 레시피 목록을 Glyphwork 화면으로 열고, 쓸 수 없으면 상자 화면으로 연다. {@code workbench.yml}의
 * {@code glyphwork.list-menu}를 비우면 늘 상자 화면이다.
 */
public final class RecipeLists implements RecipeList {
    private final WorkbenchScene scene;
    private final WorkbenchMenu menu;

    public RecipeLists(WorkbenchScene scene, WorkbenchMenu menu) {
        this.scene = scene;
        this.menu = menu;
    }

    @Override
    public boolean openList(Player player, WorkbenchSession session, Picker picker) {
        if (!scene.listAvailable()) {
            return menu.openList(player, session, picker);
        }
        scene.openList(player, session, picker, () -> {
            if (!menu.openList(player, session, picker)) {
                picker.closed(player);
            }
        });
        return true;
    }

    @Override
    public boolean showingList(UUID playerId) {
        return scene.showingList(playerId) || menu.showingList(playerId);
    }

    @Override
    public void leaveList(Player player) {
        scene.leaveList(player);
        menu.leaveList(player);
    }

    @Override
    public void update(Player player, WorkbenchSession session, WorkbenchStatus status) {
        scene.update(player, session, status);
        menu.update(player, session, status);
    }

    @Override
    public void close(Player player, StopReason reason) {
        scene.leaveList(player);
        menu.close(player, reason);
    }
}
