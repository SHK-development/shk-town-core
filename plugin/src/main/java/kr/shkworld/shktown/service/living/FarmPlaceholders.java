package kr.shkworld.shktown.service.living;

import java.util.UUID;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 농지 서류 화면의 값 (`%shktown_farm_*%`): plot_count, next_slot, next_price, next_price_raw(잔액과 비교할 숫자만), next_grade,
 * next_state. 소유 농지와 가방은 메인 스레드에서만 읽는다. 농사가 켜지지 않았으면 next_state가 closed이고 나머지는 빈 값이다.
 */
public final class FarmPlaceholders {
    public static final String PREFIX = "farm_";

    private final FarmingModule farming;
    private final MainThreadText texts;

    public FarmPlaceholders(JavaPlugin plugin, FarmingModule farming) {
        this.farming = farming;
        var server = plugin.getServer();
        this.texts = new MainThreadText(server::isPrimaryThread, task -> server.getScheduler().runTask(plugin, task),
                System::currentTimeMillis);
    }

    /** @param key 접두어까지 포함한 이름 ({@code farm_next_slot}) */
    public String placeholder(OfflinePlayer player, String key) {
        if (player == null || !player.isOnline()) {
            return "";
        }
        UUID id = player.getUniqueId();
        return texts.text(id, key, () -> farming.screenValue(id, key.substring(PREFIX.length())));
    }
}
