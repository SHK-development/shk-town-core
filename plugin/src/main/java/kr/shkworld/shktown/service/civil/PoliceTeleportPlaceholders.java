package kr.shkworld.shktown.service.civil;

import kr.shkworld.shktown.core.civil.PoliceTeleport;
import org.bukkit.OfflinePlayer;

import java.util.Optional;

/**
 * 경찰 이동 메뉴 값 (CIVIL-REQ-024). 표시 전용이고 메인 스레드에서 읽는다. 값의 뜻과 목적지 칸 규칙은
 * {@link PoliceTeleport#placeholder}가 정하고, 여기서는 플레이어의 현재 상태를 모아 넘긴다. 메뉴 단추는
 * {@code 경찰이동 %shktown_police_tp_<n>_id%}를 실행한다.
 *
 * <p>params ({@code police_tp_...}): {@code state}(ready | post | away | 빈 값=출근 경찰 아님), {@code fee}, {@code enough}
 * (yes/no), {@code count}, {@code <n>_id|name|kind}(n은 1~5, kind는 hq/office/post).
 */
public final class PoliceTeleportPlaceholders {
    public static final String PREFIX = "police_tp_";

    private final PoliceTeleportService service;

    public PoliceTeleportPlaceholders(PoliceTeleportService service) {
        this.service = service;
    }

    /** @return 모르는 키면 null */
    public String placeholder(OfflinePlayer offline, String params) {
        if (!org.bukkit.Bukkit.isPrimaryThread()) {
            return ""; // 근무 상태는 메인 스레드 전용 맵이다. 비동기 호출(HUD 등)에는 값을 주지 않는다.
        }
        var key = params.substring(PREFIX.length());
        var config = service.config();
        var places = service.places();
        var player = offline.getPlayer();
        if (player == null) {
            return PoliceTeleport.placeholder(key, config, places, false, Optional.empty(), false) == null ? null : "";
        }
        boolean enough = key.equals("enough") && service.enoughFunds(player);
        return PoliceTeleport.placeholder(key, config, places, service.onDutyPolice(player), service.here(player), enough);
    }
}
