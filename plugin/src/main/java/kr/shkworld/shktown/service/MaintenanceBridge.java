package kr.shkworld.shktown.service;

import eu.kennytv.maintenance.api.Maintenance;
import eu.kennytv.maintenance.api.MaintenanceProvider;
import kr.shkworld.shktown.core.common.MaintenanceSwitch;
import org.bukkit.Server;

import java.util.Objects;

/**
 * Maintenance 5.1 플러그인 연결 (operations.md 8.1). 상태는 공개 API로 읽고, API에 없는 시작 예약·취소는
 * 콘솔 명령({@code maintenance starttimer}·{@code aborttimer})으로 한다. 그 플러그인이 켜져 있을 때만 만든다.
 */
public final class MaintenanceBridge implements MaintenanceSwitch {
    private final Server server;
    private final Maintenance api;

    private MaintenanceBridge(Server server, Maintenance api) {
        this.server = server;
        this.api = api;
    }

    /** [메인] Maintenance가 켜져 있어야 한다. */
    public static MaintenanceBridge connect(Server server) {
        return new MaintenanceBridge(server, Objects.requireNonNull(MaintenanceProvider.get(), "Maintenance API 없음"));
    }

    @Override
    public void startTimer(int minutes) {
        server.dispatchCommand(server.getConsoleSender(), "maintenance starttimer " + minutes);
    }

    @Override
    public void abortTimer() {
        server.dispatchCommand(server.getConsoleSender(), "maintenance aborttimer");
    }

    /** 점검 시작 예약이 진행 중인가. 켜진 뒤의 종료 예약(endtimer)은 셈하지 않는다. */
    @Override
    public boolean timerRunning() {
        return !api.isMaintenance() && api.isTaskRunning();
    }

    @Override
    public boolean active() {
        return api.isMaintenance();
    }

    @Override
    public void deactivate() {
        api.setMaintenance(false);
    }
}
