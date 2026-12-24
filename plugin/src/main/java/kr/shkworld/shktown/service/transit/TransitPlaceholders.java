package kr.shkworld.shktown.service.transit;

import kr.shkworld.shktown.core.transit.BusView;
import kr.shkworld.shktown.core.transit.BusWait;
import kr.shkworld.shktown.core.transit.TaxiMenu;
import kr.shkworld.shktown.core.transit.TrainMenu;
import kr.shkworld.shktown.core.transit.TransitMenu;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;

import java.util.List;
import java.util.Optional;

/**
 * 교통 이용 메뉴의 값 ({@code %shktown_transit_...%}, ui/npc-gui.md 8.6). 표시 전용이고 메인 스레드에서만 읽는다. 값의 뜻은
 * {@link TransitMenu}, {@link BusWait}(버스 예약), {@link BusView}(버스 객실), {@link TrainMenu}, {@link TaxiMenu}가 정하고, 여기서는 플레이어의 위치와
 * 잔액을 모아 넘긴다. 메뉴 단추는 {@code 교통 이용 %shktown_transit_<n>_id%}를 실행한다.
 */
public final class TransitPlaceholders {
    public static final String PREFIX = "transit_";

    private static final TransitMenu.View NOWHERE =
            new TransitMenu.View(Optional.empty(), List.of(), index -> false, List.of());

    private final TransitUse use;
    private final TaxiDesk taxi;

    public TransitPlaceholders(TransitUse use, TaxiDesk taxi) {
        this.use = use;
        this.taxi = taxi;
    }

    /** @return 모르는 키면 null */
    public String placeholder(OfflinePlayer offline, String params) {
        if (!Bukkit.isPrimaryThread()) {
            return ""; // 위치는 메인 스레드에서만 읽는다. 비동기 호출에는 값을 주지 않는다.
        }
        var key = params.substring(PREFIX.length());
        var player = offline.getPlayer();
        if (key.equals("riding")) {
            // 버스 객실에 있는가 (방향 HUD를 숨기는 조건)
            return String.valueOf(player != null && use.buses().riding(player));
        }
        if (key.startsWith(BusView.PREFIX)) {
            return BusView.value(key, player == null ? Optional.empty() : use.buses().view(player));
        }
        if (key.startsWith(BusWait.PREFIX)) {
            return BusWait.value(key, player == null ? Optional.empty() : use.busWait(player));
        }
        if (TrainMenu.handles(key)) {
            return player == null ? "" : TrainMenu.value(key, use.tickets(player), use.train(player));
        }
        if (key.startsWith(TaxiMenu.PREFIX)) {
            var value = TaxiMenu.value(key, player == null ? TaxiMenu.View.NOWHERE : taxi.view(player));
            return player == null && value != null ? "" : value;
        }
        if (player == null) {
            return TransitMenu.value(key, NOWHERE) == null ? null : "";
        }
        return TransitMenu.value(key, use.view(player));
    }
}
