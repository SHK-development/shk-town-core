package kr.shkworld.shktown.service.workbench;

import kr.shkworld.shktown.core.workbench.CycleResult;
import kr.shkworld.shktown.core.workbench.StopReason;
import kr.shkworld.shktown.core.workbench.WorkbenchStatus;
import org.bukkit.entity.Player;

/**
 * 작업대 화면 (UI 연동 규약). 생산 엔진은 화면을 모르고 이 인터페이스로 상태만 알린다. Core 임시 GUI, Glyphwork 같은
 * 외부 화면(명령·placeholder로 연동)이 각자 구현한다. 모든 호출은 메인 스레드다.
 */
public interface WorkbenchView {
    /** 세션이 열렸을 때 한 번. */
    void open(Player player, WorkbenchSession session);

    /** 상태가 바뀌거나 진행률이 갱신될 때 (tick-interval마다). */
    void update(Player player, WorkbenchSession session, WorkbenchStatus status);

    /** 한 회차의 성공·실패가 정해졌을 때. 이어서 잠시 {@link WorkbenchSession#result()}로도 읽을 수 있다. */
    default void finished(Player player, WorkbenchSession session, CycleResult result) {}

    /** 엔진이 세션을 닫을 때 (화면이 스스로 닫혀 알린 경우는 부르지 않는다). */
    void close(Player player, StopReason reason);

    /** 화면 없이 placeholder·명령으로만 쓰는 경우 (Glyphwork 등 외부 화면). */
    WorkbenchView NONE = new WorkbenchView() {
        @Override
        public void open(Player player, WorkbenchSession session) {}

        @Override
        public void update(Player player, WorkbenchSession session, WorkbenchStatus status) {}

        @Override
        public void close(Player player, StopReason reason) {}
    };
}
