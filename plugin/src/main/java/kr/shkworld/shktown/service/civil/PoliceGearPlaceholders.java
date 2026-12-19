package kr.shkworld.shktown.service.civil;

import kr.shkworld.shktown.core.civil.PoliceGear;
import org.bukkit.OfflinePlayer;

/**
 * 경찰 장비 구매 메뉴 값 (CIVIL-REQ-023). 표시 전용이고 메인 스레드에서 읽는다. 값의 뜻은 {@link PoliceGear#placeholder}가 정한다.
 *
 * <p>params: {@code police_gear_state}(chief | member | 빈 값), {@code police_fund}·{@code police_fund_raw}(경찰 공금 잔액,
 * 쉼표 서식·숫자 그대로, 적자면 -), {@code police_gear_price_<장비>}·{@code police_gear_price_<장비>_raw}(빈 값이면 구매 불가),
 * {@code police_gear_ready_<장비>}(yes면 지금 살 수 있다, 빈 값이면 구매 불가나 지급할 아이템이 없어 준비 중).
 */
public final class PoliceGearPlaceholders {
    public static final String GEAR_PREFIX = "police_gear_";
    public static final String FUND_PREFIX = "police_fund";
    private static final String COMMON = "police_";

    private final PoliceGearService service;

    public PoliceGearPlaceholders(PoliceGearService service) {
        this.service = service;
    }

    /** @return 모르는 키면 null */
    public String placeholder(OfflinePlayer offline, String params) {
        var key = params.substring(COMMON.length());
        if (!org.bukkit.Bukkit.isPrimaryThread()) {
            // 근무 상태는 메인 스레드 전용 맵이다. 비동기 호출(HUD 등)에는 값을 주지 않는다.
            return PoliceGear.placeholder(key, service.config(), PoliceGear.Viewer.NONE, service.fund()) == null ? null : "";
        }
        return PoliceGear.placeholder(key, service.config(), service.viewer(offline), service.fund());
    }
}
