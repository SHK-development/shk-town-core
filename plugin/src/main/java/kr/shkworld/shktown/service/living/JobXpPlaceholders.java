package kr.shkworld.shktown.service.living;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * `%shktown_xp_title%`, `%shktown_xp_gain%`, `%shktown_xp_detail%`(글자)와 `%shktown_xp_current%`, `%shktown_xp_need%`(게이지 숫자).
 * BetterHud 팝업이 읽는다. `%shktown_status_*%`는 NPC 메뉴가 읽는 상태 값이다 ({@link LivingStatus}).
 * PlaceholderAPI가 있을 때만 이 클래스를 불러온다 (없으면 클래스 로딩 오류가 나지 않게 {@link JobXpHud}가 직접 참조하지 않는다).
 */
public final class JobXpPlaceholders extends PlaceholderExpansion {
    private final JavaPlugin plugin;
    private final JobXpHud hud;

    private final LivingStatusFeed status;
    private volatile java.util.function.Function<java.util.UUID, String> fonts;

    /** 플레이어 글꼴 조회를 연결한다 (`%shktown_ui_font%`). */
    public void fonts(java.util.function.Function<java.util.UUID, String> fonts) {
        this.fonts = fonts;
    }

    public JobXpPlaceholders(JavaPlugin plugin, JobXpHud hud, LivingStatusFeed status) {
        this.plugin = plugin;
        this.hud = hud;
        this.status = status;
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
        if (player == null) {
            return "";
        }
        // %shktown_ui_font%: 플레이어 UI 글꼴 ID (PlayerFont). 글꼴 기능이 꺼져 있으면 빈 값.
        if (params.equals("ui_font")) {
            var lookup = fonts;
            return lookup == null ? "" : lookup.apply(player.getUniqueId());
        }
        return params.startsWith(LivingStatusFeed.PREFIX)
                ? status.text(player.getUniqueId(), params.substring(LivingStatusFeed.PREFIX.length()))
                : hud.text(player.getUniqueId(), params);
    }
}
