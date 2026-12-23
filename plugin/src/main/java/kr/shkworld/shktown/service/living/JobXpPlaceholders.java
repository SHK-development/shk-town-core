package kr.shkworld.shktown.service.living;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * `%shktown_xp_title%`, `%shktown_xp_gain%`, `%shktown_xp_detail%`(글자)와 `%shktown_xp_current%`, `%shktown_xp_need%`(게이지 숫자).
 * BetterHud 팝업이 읽는다. `%shktown_status_*%`는 NPC 메뉴가 읽는 상태 값이다 ({@link LivingStatus}).
 * `%shktown_owned_<아이템 ID>%`는 가방에 있는 아이템 수다 (ID에서 shktown:은 뺀다).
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

    private volatile java.util.function.BiFunction<java.util.UUID, String, String> health;

    /** 공통 가상 체력을 연결한다 (`%shktown_health%`·`_current`·`_max`, POL-048·058). 접속 중이면 늘 값이 있다. */
    public void health(java.util.function.BiFunction<java.util.UUID, String, String> health) {
        this.health = health;
    }

    private static final java.util.Set<String> VITAL_EMPTY_FLAGS =
            java.util.Set.of("health_empty", "hunger_empty", "thirst_empty");

    private volatile java.util.function.BiFunction<java.util.UUID, String, String> vitals;

    /**
     * 능력치·버프를 연결한다 (`%shktown_hunger%`·`_thirst%`·`_buff_*%`, `health_state`·`health_empty`, POL-089).
     * 이 함수가 null을 돌려주면 다른 값으로 넘어간다.
     */
    public void vitals(java.util.function.BiFunction<java.util.UUID, String, String> vitals) {
        this.vitals = vitals;
    }

    /** 접두어 → 다른 기능이 연결한 값 (params 전체를 넘긴다). */
    private final java.util.Map<String, java.util.function.BiFunction<OfflinePlayer, String, String>> extensions =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 다른 기능의 값을 연결한다: params가 접두어로 시작하면 그 기능이 답한다 (연결 전이면 빈 값). 예: 은행 앱
     * {@code bank_}·{@code online_} (BANK-REQ-014), 수첩 전문 탭 {@code pro_slots_} (LICENSE-REQ-033), 프리미엄
     * {@code premium_} (PREMIUM-REQ-008).
     */
    public void extend(java.util.function.BiFunction<OfflinePlayer, String, String> values, String... prefixes) {
        for (var prefix : prefixes) {
            extensions.put(prefix, values);
        }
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
        // BetterHud 조건은 빈 문자열을 비교하지 못한다. 능력치 기능이 꺼져 있어도 HUD의 바닥남 판정에는 값을 준다.
        if (VITAL_EMPTY_FLAGS.contains(params)) {
            return "false";
        }
        if (params.equals("health") || params.startsWith("health_")) {
            var lookup = health;
            return lookup == null ? "" : lookup.apply(player.getUniqueId(), params);
        }
        if (params.equals("badge_notebook")) {
            return notebookBadge(player.getUniqueId());
        }
        for (var extension : extensions.entrySet()) {
            if (params.startsWith(extension.getKey())) {
                return extension.getValue().apply(player, params);
            }
        }
        if (params.startsWith("slaughter_")) {
            var lookup = slaughter;
            return lookup == null ? "" : lookup.apply(player.getUniqueId(), params);
        }
        if (params.startsWith("setting_")) {
            var name = kr.shkworld.shktown.core.common.Preference.byPlaceholder(params.substring("setting_".length()));
            return name.map(p -> String.valueOf(preferences.enabled(player.getUniqueId(), p))).orElse("");
        }
        if (params.startsWith(LivingStatusFeed.OWNED)) {
            return status.owned(player.getUniqueId(), params.substring(LivingStatusFeed.OWNED.length()));
        }
        return params.startsWith(LivingStatusFeed.PREFIX)
                ? status.text(player.getUniqueId(), params.substring(LivingStatusFeed.PREFIX.length()))
                : hud.text(player.getUniqueId(), params);
    }

    /**
     * 폰 배지 {@code %shktown_badge_notebook%}: 생활 라이센스 중 하나라도 지금 승급할 수 있으면 {@code true}
     * (수첩 {@code _promote_state}가 ready). 판정은 수첩 값과 같다 (LICENSE-REQ-032).
     */
    private String notebookBadge(java.util.UUID player) {
        for (var license : kr.shkworld.shktown.core.license.LicenseType.values()) {
            if (license.getCategory() == kr.shkworld.shktown.core.license.LicenseCategory.LIFE
                    && PromotionChecklist.READY.equals(status.text(player, license.getId() + "_promote_state"))) {
                return "true";
            }
        }
        return "false";
    }
}
