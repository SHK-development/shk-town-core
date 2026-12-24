package kr.shkworld.shktown.service.workbench;

import kr.shkworld.shktown.core.workbench.Recipe;
import kr.shkworld.shktown.core.workbench.StopReason;
import kr.shkworld.shktown.core.workbench.WorkbenchStatus;
import org.bukkit.entity.Player;

import java.util.UUID;

/** 작업대의 전체 레시피 목록(즐겨찾기·제작 가능·잠김)을 재료를 직접 올리는 조리대에서도 여는 창구. 메인 스레드에서만 쓴다. */
public interface RecipeList {
    /** 목록에서 한 일을 받는다. */
    interface Picker {
        /**
         * 레시피를 골랐다. 목록은 그대로 열려 있으므로, 고른 뒤 다른 화면으로 넘어갈지는 받는 쪽이 정한다.
         *
         * @param all 만들 수 있는 만큼 모두 올리라는 뜻 (Shift 클릭)
         */
        void picked(Player player, Recipe recipe, boolean all);

        /** 뒤로 가기를 눌렀다. */
        void back(Player player);

        /** 플레이어가 목록 창을 닫았다. */
        void closed(Player player);
    }

    /** @return 창을 열지 못했으면 false */
    boolean openList(Player player, WorkbenchSession session, Picker picker);

    /** 이 플레이어가 목록을 보고 있는가. */
    boolean showingList(UUID playerId);

    /** 다른 창을 바로 이어서 연다: 이때 오는 목록 창의 닫힘은 {@link Picker#closed}로 알리지 않는다. */
    void leaveList(Player player);

    void update(Player player, WorkbenchSession session, WorkbenchStatus status);

    void close(Player player, StopReason reason);
}
