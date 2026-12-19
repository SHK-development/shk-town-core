package kr.shkworld.shktown.service.gm;

import kr.shkworld.shktown.core.civil.CivilRules;
import kr.shkworld.shktown.core.gm.GmCivilRanks;
import kr.shkworld.shktown.core.gm.GmLookups;
import org.bukkit.OfflinePlayer;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * GM 조회 화면의 {@code %shktown_gm_<키>%} (T-CORE-037). 값은 조회를 연 GM 본인이 지금 GM 권한을 가졌을 때만 나간다.
 * 다른 GM, 권한이 없는 사람, 요청자가 없는 호출(콘솔 등)에는 빈 문자열이다. 모르는 키도 빈 문자열이다.
 *
 * <ul>
 *   <li>조회 상태: {@code gm_loaded}(true/false), {@code gm_target}(대상 이름), {@code gm_target_uuid}, {@code gm_loaded_at}</li>
 *   <li>접속: {@code gm_online}("온라인"/"오프라인"), {@code gm_last_seen}</li>
 *   <li>돈: {@code gm_balance}("1,234,567", Vault 잔액), {@code gm_balance_raw}, {@code gm_ledger}(장부상 잔액), {@code gm_ledger_raw},
 *       {@code gm_credit}(크레딧 CD)</li>
 *   <li>프리미엄: {@code gm_premium}("이용 중"/"만료"/"없음"), {@code gm_premium_until}</li>
 *   <li>생활 라이센스: {@code gm_life_<id>}("3급 (120)"), {@code gm_life_<id>_grade}, {@code gm_life_<id>_xp}.
 *       id = woodcutting·mining·fishing·farming·skinning. 라이센스가 없으면 빈 값</li>
 *   <li>전문 라이센스: {@code gm_pro_<id>}("준2급 (40) 장착"), {@code gm_pro_<id>_grade}, {@code _xp}, {@code _active}(true/false),
 *       {@code gm_pro_slots}("2/3"), {@code gm_pro_equipped}("요리, 감정"). id = crafting·recycling·woodworking·smelting·cooking·theft·appraisal</li>
 *   <li>공무직: {@code gm_civil_agency}, {@code gm_civil_rank} (소속이 없으면 빈 값)</li>
 *   <li>직급 선택 화면: {@code gm_civil_ranks_<기관>_count}, {@code gm_civil_ranks_<기관>_<n>_name|code}
 *       ({@link GmCivilRanks}, 조회 대상과 상관없다)</li>
 *   <li>능력치: {@code gm_vital_<id>} (hunger·thirst 등 반올림한 값)</li>
 *   <li>실행 확인 (확인 화면, {@link GmActions}): {@code gm_pending}(true/false), {@code gm_pending_stage}(input/reason/ready),
 *       {@code gm_pending_target}, {@code gm_pending_action}(동작 이름), {@code gm_pending_content}(내용),
 *       {@code gm_pending_reason}(고른 사유, 없으면 빈 값), {@code gm_reason_<n>}(n번째 대표 사유, 1부터. 없으면 빈 값)</li>
 * </ul>
 * 불러오지 못한 항목은 0이 아니라 빈 값이다 (GM이 0원으로 오해하지 않도록).
 */
public final class GmPlaceholders {
    public static final String PREFIX = "gm_";
    private static final String CIVIL_RANKS = "civil_ranks_";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final GmLookups lookups;
    private final GmActions actions;
    private final String permission;
    private final ZoneId zone;
    private final LongSupplier clock;
    private final Supplier<CivilRules> civilRules;

    /** @param civilRules 공무직 규칙 (공무직이 꺼져 있으면 null을 돌려준다) */
    public GmPlaceholders(GmLookups lookups, GmActions actions, String permission, ZoneId zone, LongSupplier clock,
                          Supplier<CivilRules> civilRules) {
        this.civilRules = civilRules;
        this.lookups = lookups;
        this.actions = actions;
        this.permission = permission;
        this.zone = zone;
        this.clock = clock;
    }

    /** @param params {@code gm_}으로 시작하는 전체 키. 항상 문자열을 돌려준다 (모르는 키·권한 없음은 빈 문자열). */
    public String placeholder(OfflinePlayer viewer, String params) {
        if (viewer == null || !params.startsWith(PREFIX)) {
            return "";
        }
        var online = viewer.getPlayer();
        boolean holds = online != null && online.hasPermission(permission);
        var key = params.substring(PREFIX.length());
        if (key.startsWith("pending") || key.startsWith("reason_")) {
            return holds ? pending(viewer.getUniqueId(), key) : "";
        }
        if (key.startsWith(CIVIL_RANKS)) {
            if (!holds) {
                return "";
            }
            var value = GmCivilRanks.value(civilRules.get(), key.substring(CIVIL_RANKS.length()));
            return value == null ? "" : value;
        }
        if (key.equals("loaded")) {
            return String.valueOf(lookups.viewable(viewer.getUniqueId(), holds).isPresent());
        }
        var lookup = lookups.viewable(viewer.getUniqueId(), holds).orElse(null);
        if (lookup == null) {
            return "";
        }
        var value = switch (key) {
            case "target" -> lookup.targetName();
            case "target_uuid" -> lookup.target().toString();
            case "loaded_at" -> TIME.format(Instant.ofEpochMilli(lookup.loadedAt()).atZone(zone));
            default -> lookup.snapshot().value(key, zone, clock.getAsLong());
        };
        return value == null ? "" : value;
    }

    private String pending(java.util.UUID viewer, String key) {
        var current = actions.pending(viewer).orElse(null);
        if (key.equals("pending")) {
            return String.valueOf(current != null);
        }
        if (current == null) {
            return "";
        }
        if (key.startsWith("reason_")) {
            int index;
            try {
                index = Integer.parseInt(key.substring("reason_".length())) - 1;
            } catch (NumberFormatException e) {
                return "";
            }
            var list = actions.reasons(current.action());
            return index >= 0 && index < list.size() ? list.get(index) : "";
        }
        var value = switch (key) {
            case "pending_stage" -> current.stage().name().toLowerCase(java.util.Locale.ROOT);
            case "pending_target" -> current.targetName();
            case "pending_action" -> current.action().label();
            case "pending_content" -> actions.content(current);
            case "pending_reason" -> current.reason();
            default -> null;
        };
        return value == null ? "" : value;
    }
}
