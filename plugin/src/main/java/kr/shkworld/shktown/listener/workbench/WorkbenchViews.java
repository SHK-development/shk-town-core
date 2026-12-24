package kr.shkworld.shktown.listener.workbench;

import kr.shkworld.shktown.core.workbench.StopReason;
import kr.shkworld.shktown.core.workbench.WorkbenchStatus;
import kr.shkworld.shktown.service.workbench.CookingBench;
import kr.shkworld.shktown.service.workbench.RecipeList;
import kr.shkworld.shktown.service.workbench.WorkbenchSession;
import kr.shkworld.shktown.service.workbench.WorkbenchView;
import org.bukkit.entity.Player;

/**
 * 작업대마다 알맞은 화면을 고른다: 요리 조리대 화면을 쓰도록 설정된 조리대({@code workbench.yml}의 {@code cooking-benches})는
 * {@link CookingBenchView}, 나머지는 기존 {@link WorkbenchMenu}. 작업대를 여는 곳은 이 화면 하나만 알면 된다.
 */
public final class WorkbenchViews implements WorkbenchView {
    private final CookingBench bench;
    private final WorkbenchView menu;
    private final WorkbenchView benchView;
    private final RecipeList list;

    public WorkbenchViews(CookingBench bench, WorkbenchView menu, WorkbenchView benchView, RecipeList list) {
        this.bench = bench;
        this.menu = menu;
        this.benchView = benchView;
        this.list = list;
    }

    private WorkbenchView of(WorkbenchSession session) {
        return bench.handles(session.placed().station().id()) ? benchView : menu;
    }

    @Override
    public void open(Player player, WorkbenchSession session) {
        of(session).open(player, session);
    }

    @Override
    public void update(Player player, WorkbenchSession session, WorkbenchStatus status) {
        of(session).update(player, session, status);
        if (of(session) != menu) {
            list.update(player, session, status); // 조리대에서 전체 레시피 목록을 보고 있으면 목록도 맞춘다
        }
    }

    /** 닫는 쪽은 세션이 없어 어느 화면인지 모르므로 모두 부른다: 열려 있지 않은 화면은 아무것도 하지 않는다. */
    @Override
    public void close(Player player, StopReason reason) {
        menu.close(player, reason);
        list.close(player, reason);
        benchView.close(player, reason);
    }
}
