package kr.shkworld.shktown.core.gm;

import kr.shkworld.shktown.core.common.Won;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;

/**
 * GM 조회 화면이 보여 주는 플레이어 한 명의 읽기 전용 스냅샷 (T-CORE-037). 조회 시각의 DB·경제 값을 복사한 것이며
 * 이후 변하지 않는다. 읽지 못한 항목은 {@link #failed}에 이름이 들어가고 그 값은 빈 문자열로 나간다.
 *
 * <p>{@link #value}가 {@code %shktown_gm_<키>%}의 키 → 값 규칙이다. 모르는 키는 {@code null}이며 호출한 쪽이 빈 문자열로 바꾼다.
 */
public record GmSnapshot(
        boolean online,
        OptionalLong lastSeenMillis,
        OptionalLong balance,
        OptionalLong ledger,
        OptionalLong credit,
        OptionalLong premiumExpiresAt,
        Map<String, Life> life,
        Map<String, Professional> professional,
        int slotUsed,
        int slotCapacity,
        List<String> equipped,
        String civilAgency,
        String civilRank,
        Map<String, Double> vitals,
        Set<String> failed) {

    /** 섹션 이름 (failed에 들어가는 값). */
    public static final String BALANCE = "balance";
    public static final String LEDGER = "ledger";
    public static final String CREDIT = "credit";
    public static final String PREMIUM = "premium";
    public static final String LIFE = "life";
    public static final String PROFESSIONAL = "professional";
    public static final String CIVIL = "civil";
    public static final String VITALS = "vitals";

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    /** 생활 라이센스. 등급은 숫자(N급)다. */
    public record Life(int grade, int experience) {}

    /** 전문 라이센스. {@code gradeLabel}은 "3급"·"준2급" 같은 표시 이름이다. */
    public record Professional(String gradeLabel, int experience, boolean active) {}

    public GmSnapshot {
        life = Map.copyOf(life);
        professional = Map.copyOf(professional);
        equipped = List.copyOf(equipped);
        vitals = Map.copyOf(vitals);
        failed = Set.copyOf(failed);
    }

    /** 키에 맞는 표시 값. 읽지 못한 항목은 빈 문자열, 알 수 없는 키는 {@code null}. {@code nowMillis}는 프리미엄 만료 판정용. */
    public String value(String key, ZoneId zone, long nowMillis) {
        return switch (key) {
            case "online" -> online ? "온라인" : "오프라인";
            case "last_seen" -> lastSeenMillis.isPresent() ? time(lastSeenMillis.getAsLong(), zone) : "";
            case "balance" -> money(balance, BALANCE, true);
            case "balance_raw" -> money(balance, BALANCE, false);
            case "ledger" -> money(ledger, LEDGER, true);
            case "ledger_raw" -> money(ledger, LEDGER, false);
            case "credit" -> number(credit, CREDIT);
            case "premium" -> premium(nowMillis);
            case "premium_until" -> premiumExpiresAt.isPresent() && !failed.contains(PREMIUM)
                    ? time(premiumExpiresAt.getAsLong(), zone) : "";
            case "pro_slots" -> failed.contains(PROFESSIONAL) ? "" : slotUsed + "/" + slotCapacity;
            case "pro_equipped" -> failed.contains(PROFESSIONAL) ? "" : String.join(", ", equipped);
            case "civil_agency" -> failed.contains(CIVIL) ? "" : civilAgency;
            case "civil_rank" -> failed.contains(CIVIL) ? "" : civilRank;
            default -> dynamic(key);
        };
    }

    private String dynamic(String key) {
        if (key.startsWith("life_")) {
            return life(key.substring("life_".length()));
        }
        if (key.startsWith("pro_")) {
            return professional(key.substring("pro_".length()));
        }
        if (key.startsWith("vital_")) {
            if (failed.contains(VITALS)) {
                return "";
            }
            var amount = vitals.get(key.substring("vital_".length()));
            return amount == null ? "" : String.valueOf(Math.round(amount));
        }
        return null;
    }

    /** {@code <생활id>} = "3급 (120)", {@code <생활id>_grade}, {@code <생활id>_xp}. 라이센스가 없으면 빈 문자열. */
    private String life(String rest) {
        if (failed.contains(LIFE)) {
            return "";
        }
        if (rest.endsWith("_grade")) {
            var entry = life.get(rest.substring(0, rest.length() - "_grade".length()));
            return entry == null ? "" : String.valueOf(entry.grade());
        }
        if (rest.endsWith("_xp")) {
            var entry = life.get(rest.substring(0, rest.length() - "_xp".length()));
            return entry == null ? "" : String.valueOf(entry.experience());
        }
        var entry = life.get(rest);
        return entry == null ? "" : entry.grade() + "급 (" + Won.format(entry.experience()) + ")";
    }

    /** {@code pro_<전문id>} = "준2급 (120) 장착", {@code _grade}, {@code _xp}, {@code _active}. 면허가 없으면 빈 문자열. */
    private String professional(String rest) {
        if (failed.contains(PROFESSIONAL)) {
            return "";
        }
        if (rest.endsWith("_grade")) {
            var entry = professional.get(rest.substring(0, rest.length() - "_grade".length()));
            return entry == null ? "" : entry.gradeLabel();
        }
        if (rest.endsWith("_xp")) {
            var entry = professional.get(rest.substring(0, rest.length() - "_xp".length()));
            return entry == null ? "" : String.valueOf(entry.experience());
        }
        if (rest.endsWith("_active")) {
            var entry = professional.get(rest.substring(0, rest.length() - "_active".length()));
            return entry == null ? "" : String.valueOf(entry.active());
        }
        var entry = professional.get(rest);
        return entry == null ? "" : entry.gradeLabel() + " (" + Won.format(entry.experience()) + ")" + (entry.active() ? " 장착" : "");
    }

    private String money(OptionalLong amount, String section, boolean formatted) {
        if (failed.contains(section) || amount.isEmpty()) {
            return "";
        }
        return formatted ? Won.format(amount.getAsLong()) : String.valueOf(amount.getAsLong());
    }

    private String number(OptionalLong amount, String section) {
        return failed.contains(section) || amount.isEmpty() ? "" : Won.format(amount.getAsLong());
    }

    private String premium(long nowMillis) {
        if (failed.contains(PREMIUM)) {
            return "";
        }
        if (premiumExpiresAt.isEmpty()) {
            return "없음";
        }
        return premiumExpiresAt.getAsLong() > nowMillis ? "이용 중" : "만료";
    }

    private static String time(long millis, ZoneId zone) {
        return TIME.format(Instant.ofEpochMilli(millis).atZone(zone));
    }
}
