package kr.shkworld.shktown.integration.placeholder;

import kr.shkworld.shktown.core.common.Won;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;

/**
 * `%shktown_money_short%`: 왼쪽 위 잔액 HUD에 쓰는 한국어 축약 잔액 ("1.2만", "3억").
 * BetterHud는 비동기로 값을 읽으므로 메인 스레드 전용 상태를 쓰지 않는다. Vault 잔액만 읽으며, 이는 전에 쓰던
 * `%vault_eco_balance_formatted%`와 같은 호출이다. 은행 앱의 `%shktown_bank_balance%`는 메인 스레드에서만 값을 준다.
 */
public final class MoneyPlaceholders {
    public static final String PREFIX = "money_";

    private MoneyPlaceholders() {
    }

    /** 모르는 키는 null, 경제 플러그인이 없으면 빈 값. */
    public static String value(OfflinePlayer player, String key) {
        if (!key.equals("money_short")) {
            return null;
        }
        var registration = Bukkit.getServicesManager().getRegistration(Economy.class);
        return registration == null ? ""
                : Won.compact((long) Math.floor(registration.getProvider().getBalance(player)));
    }
}
