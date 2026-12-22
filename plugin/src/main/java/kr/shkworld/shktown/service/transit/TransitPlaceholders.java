package kr.shkworld.shktown.service.transit;

import kr.shkworld.shktown.core.transit.BusView;
import kr.shkworld.shktown.core.transit.TransitMenu;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;

import java.util.List;
import java.util.Optional;

/**
 * 교통 이용 메뉴의 값 ({@code %shktown_transit_...%}, ui/npc-gui.md 8.6). 표시 전용이고 메인 스레드에서만 읽는다. 값의 뜻은
 * {@link TransitMenu}와 {@link BusView}(버스 대기·탑승 화면)가 정하고, 여기서는 플레이어의 위치와 잔액을 모아 넘긴다. 메뉴 단추는 {@code 교통 이용 %shktown_transit_<n>_id%}를
 * 실행한다.
 */
public final class TransitPlaceholders {
    public static final String PREFIX = "transit_";

    private final TransitUse use;

    public TransitPlaceholders(TransitUse use) {
        this.use = use;
    }

    /** @return 모르는 키면 null */
    public String placeholder(OfflinePlayer offline, String params) {
        if (!Bukkit.isPrimaryThread()) {
            return ""; // 위치는 메인 스레드에서만 읽는다. 비동기 호출에는 값을 주지 않는다.
        }
        var key = params.substring(PREFIX.length());
        var player = offline.getPlayer();
        if (key.startsWith(BusView.PREFIX)) {
            return BusView.value(key, player == null ? Optional.empty() : use.buses().view(player));
        }
        if (player == null) {
            return TransitMenu.value(key, Optional.empty(), List.of(), index -> false) == null ? null : "";
        }
        var here = use.here(player);
        var config = use.config();
        var options = use.options(config, here);
        return TransitMenu.value(key, here, options, index -> use.enough(player, options.get(index)),
                index -> use.nextBus(config, here, options.get(index)));
    }
}
