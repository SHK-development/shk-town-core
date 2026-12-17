package kr.shkworld.shktown.config.parttime;

import kr.shkworld.shktown.config.ConfigInts;
import kr.shkworld.shktown.core.parttime.PartTimePay;
import kr.shkworld.shktown.core.parttime.PartTimeWages;
import org.bukkit.configuration.ConfigurationSection;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;

/**
 * config.yml {@code parttime:}의 급여 규칙: 시급·최대 근무(일반·프리미엄)·주기·단위와 시급 변경 일정 (아르바이트 기획서 3나·3다).
 * 잘못된 값은 {@link IllegalArgumentException}으로 알린다 (기동 로그, 잠수 알바를 켜지 않음).
 */
public final class PartTimeConfig {
    public static final String DEFAULT_TIMEZONE = "Asia/Seoul";

    private PartTimeConfig() {
    }

    /** @param section {@code parttime:}. 없으면 기획서 기본값 (9,000원·3시간·프리미엄 6시간·10분·600원, 변경 없음) */
    public static PartTimeWages wages(ConfigurationSection section) {
        if (section == null) {
            return PartTimeWages.fixed(new PartTimePay(9_000, 180));
        }
        var pay = new PartTimePay(
                ConfigInts.optionalLong(section, "hourly-wage", 9_000),
                ConfigInts.optional(section, "max-minutes", 180),
                ConfigInts.optional(section, "premium-max-minutes", PartTimePay.DEFAULT_PREMIUM_MAX_MINUTES),
                ConfigInts.optional(section, "pay-period-minutes", PartTimePay.DEFAULT_PERIOD_MINUTES),
                ConfigInts.optionalLong(section, "wage-unit", PartTimePay.DEFAULT_WAGE_UNIT));
        try {
            var zone = ZoneId.of(section.getString("timezone", DEFAULT_TIMEZONE));
            var changes = new ArrayList<PartTimeWages.Change>();
            for (var entry : section.getMapList("wage-changes")) {
                var from = entry.get("from");
                if (from == null || !(entry.get("hourly-wage") instanceof Number wage)) {
                    throw new IllegalArgumentException(
                            "parttime.wage-changes 항목에는 from(월요일 날짜)과 hourly-wage가 있어야 합니다: " + entry);
                }
                // 따옴표 없는 날짜는 YAML이 Date(UTC 자정)로 읽는다
                var monday = from instanceof Date date
                        ? date.toInstant().atZone(ZoneOffset.UTC).toLocalDate()
                        : LocalDate.parse(from.toString());
                changes.add(PartTimeWages.onMonday(monday, wage.longValue(), zone));
            }
            return new PartTimeWages(pay, changes);
        } catch (DateTimeException e) {
            throw new IllegalArgumentException("parttime.timezone 또는 wage-changes 날짜가 올바르지 않습니다: " + e.getMessage(), e);
        }
    }
}
