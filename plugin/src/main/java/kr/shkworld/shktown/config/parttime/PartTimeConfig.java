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
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * config.yml {@code parttime:}의 급여 규칙: 시급·최대 근무(일반·프리미엄)·주기·단위와 시급 변경 일정 (아르바이트 기획서 3나·3다).
 * 잘못된 값은 {@link IllegalArgumentException}으로 알린다 (기동 로그, 잠수 알바를 켜지 않음).
 * {@code wage-changes}의 형식이 틀린 항목(목록이 아님·맵이 아님·키 빠짐)은 경고를 남기고 건너뛴다. 시급 값 자체가 틀리면
 * (소수·음수·단위 불일치) 날짜 오류와 같이 거부한다 (PM 2026-12-18, QA L2).
 */
public final class PartTimeConfig {
    public static final String DEFAULT_TIMEZONE = "Asia/Seoul";

    private PartTimeConfig() {
    }

    /**
     * @param section {@code parttime:}. 없으면 기획서 기본값 (9,000원·3시간·프리미엄 6시간·10분·600원, 변경 없음)
     * @param warn    건너뛴 {@code wage-changes} 항목 경고 (기동 로그)
     */
    public static PartTimeWages wages(ConfigurationSection section, Consumer<String> warn) {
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
            // getMapList는 목록이 아니거나 맵이 아닌 항목을 말없이 버린다: 시급(돈) 변경이 빠진 것을 알 수 있게 직접 읽는다 (QA L2)
            List<?> items = List.of();
            if (section.isList("wage-changes")) {
                items = section.getList("wage-changes");
            } else if (section.isSet("wage-changes")) {
                warn.accept("parttime.wage-changes가 목록이 아니라 시급 변경을 모두 건너뜁니다 (항목마다 - 로 시작): "
                        + section.get("wage-changes"));
            }
            for (var item : items) {
                if (!(item instanceof Map<?, ?> entry) || entry.get("from") == null || entry.get("hourly-wage") == null) {
                    warn.accept("parttime.wage-changes 항목을 건너뜁니다 ({from: 월요일 날짜, hourly-wage: 시급} 형식이 아님): " + item);
                    continue;
                }
                var from = entry.get("from");
                var value = entry.get("hourly-wage");
                if (!(value instanceof Integer || value instanceof Long)) {
                    throw new IllegalArgumentException("parttime.wage-changes hourly-wage는 정수여야 합니다: " + entry);
                }
                var wage = (Number) value;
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
