package kr.shkworld.shktown.service.living;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * `%shktown_xp_title%`, `%shktown_xp_gain%`, `%shktown_xp_detail%`(글자)와 `%shktown_xp_current%`, `%shktown_xp_need%`(게이지 숫자).
 * BetterHud 팝업이 읽는다.
 * PlaceholderAPI가 있을 때만 이 클래스를 불러온다 (없으면 클래스 로딩 오류가 나지 않게 {@link JobXpHud}가 직접 참조하지 않는다).
 */
public final class JobXpPlaceholders extends PlaceholderExpansion {
    private final JavaPlugin plugin;
    private final JobXpHud hud;

    public JobXpPlaceholders(JavaPlugin plugin, JobXpHud hud) {
        this.plugin = plugin;
        this.hud = hud;
    }

    @Override
    public String getIdentifier() {
        return "shktown";
    }

    @Override
    public String getAuthor() {
        return "SHK TOWN";
    }

    @Override
    public String getVersion() {
        return plugin.getPluginMeta().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public String onRequest(OfflinePlayer player, String params) {
        return player == null ? "" : hud.text(player.getUniqueId(), params);
    }
}
