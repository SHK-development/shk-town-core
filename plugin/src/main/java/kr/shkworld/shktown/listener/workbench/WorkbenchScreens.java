package kr.shkworld.shktown.listener.workbench;

import kr.shkworld.shktown.service.workbench.WorkbenchEngine;
import kr.shkworld.shktown.service.workbench.WorkbenchView;

/** 작업대를 열 때 쓸 화면을 고른다 ({@code workbench.yml}의 {@code stations.<ID>.screen}). 고른 화면은 닫을 때까지 그대로다. */
public record WorkbenchScreens(WorkbenchEngine engine, WorkbenchView menu, WorkbenchScene scene) {
    /** 설정이 정한 화면. Glyphwork를 쓸 수 없으면 상자 화면으로 연다. */
    public WorkbenchView of(String stationId) {
        boolean glyphwork = engine.config().station(stationId).filter(placed -> placed.scene()).isPresent();
        return glyphwork ? sceneOrMenu() : menu;
    }

    public WorkbenchView sceneOrMenu() {
        return scene.available() ? scene : menu;
    }
}
