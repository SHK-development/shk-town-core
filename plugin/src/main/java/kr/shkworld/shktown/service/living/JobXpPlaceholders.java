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

    private volatile kr.shkworld.shktown.core.common.Preferences preferences = kr.shkworld.shktown.core.common.Preferences.DEFAULTS;

    /** 개인 설정 조회를 연결한다 (`%shktown_setting_<hud|bgm|sfx|hints>%`: true/false). */
    public void preferences(kr.shkworld.shktown.core.common.Preferences preferences) {
        this.preferences = preferences;
    }

    private volatile java.util.function.Predicate<java.util.UUID> farmProtection;

    /** 미성숙 작물 보호 상태 조회를 연결한다 (`%shktown_setting_farm%`: true/false). 농사가 꺼져 있으면 빈 값. */
    public void farmProtection(java.util.function.Predicate<java.util.UUID> farmProtection) {
        this.farmProtection = farmProtection;
    }

    private volatile java.util.function.BiFunction<java.util.UUID, String, String> slaughter;

    /** 도축 HUD 값을 연결한다 (`%shktown_slaughter_*%`). 세션 밖은 빈 값. */
    public void slaughter(java.util.function.BiFunction<java.util.UUID, String, String> slaughter) {
        this.slaughter = slaughter;
    }

    private volatile java.util.function.BiFunction<java.util.UUID, String, String> ems;

    /** 119 폰 앱 값을 연결한다 (`%shktown_ems_*%`, medical.md). 연결 전에는 빈 값. */
    public void ems(java.util.function.BiFunction<java.util.UUID, String, String> ems) {
        this.ems = ems;
    }

    private volatile java.util.function.BiFunction<java.util.UUID, String, String> health;

    /** 공통 가상 체력을 연결한다 (`%shktown_health%`·`_current`·`_max`, POL-048·058). 접속 중이면 늘 값이 있다. */
    public void health(java.util.function.BiFunction<java.util.UUID, String, String> health) {
        this.health = health;
    }

    private volatile java.util.function.BiFunction<java.util.UUID, String, String> vitals;

    /**
     * 능력치·버프를 연결한다 (`%shktown_hunger%`·`_thirst%`·`_buff_*%`, `health_state`·`health_empty`, POL-089).
     * 이 함수가 null을 돌려주면 다른 값으로 넘어간다.
     */
    public void vitals(java.util.function.BiFunction<java.util.UUID, String, String> vitals) {
        this.vitals = vitals;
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
        if (params.equals("setting_farm")) {
            var lookup = farmProtection;
            return lookup == null ? "" : String.valueOf(lookup.test(player.getUniqueId()));
        }
        var vitalLookup = vitals;
        if (vitalLookup != null) {
            var value = vitalLookup.apply(player.getUniqueId(), params);
            if (value != null) {
                return value;
            }
        }
        if (params.equals("health") || params.startsWith("health_")) {
            var lookup = health;
            return lookup == null ? "" : lookup.apply(player.getUniqueId(), params);
        }
        if (params.startsWith("ems_")) {
            var lookup = ems;
            return lookup == null ? "" : lookup.apply(player.getUniqueId(), params);
        }
        if (params.startsWith("slaughter_")) {
            var lookup = slaughter;
            return lookup == null ? "" : lookup.apply(player.getUniqueId(), params);
        }
        if (params.startsWith("setting_")) {
            var name = kr.shkworld.shktown.core.common.Preference.byPlaceholder(params.substring("setting_".length()));
            return name.map(p -> String.valueOf(preferences.enabled(player.getUniqueId(), p))).orElse("");
        }
        return params.startsWith(LivingStatusFeed.PREFIX)
                ? status.text(player.getUniqueId(), params.substring(LivingStatusFeed.PREFIX.length()))
                : hud.text(player.getUniqueId(), params);
    }
}
