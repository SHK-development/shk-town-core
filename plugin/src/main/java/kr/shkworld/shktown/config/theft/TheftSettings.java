package kr.shkworld.shktown.config.theft;

import kr.shkworld.shktown.core.license.ProfessionalGrade;
import kr.shkworld.shktown.core.theft.Facility;
import kr.shkworld.shktown.core.theft.TheftOdds;
import org.bukkit.configuration.ConfigurationSection;

/**
 * theft.yml의 {@code theft:} 절. 시간은 밀리초로 바꿔 둔다. 값이 잘못되면 IllegalArgumentException(절도 전체를 끈다).
 *
 * @param lockpickMillis 락픽 상호작용 시간
 */
public record TheftSettings(TheftOdds odds, long lockpickMillis, Site vending, Provisional provisional) {
    /** 기획서 미정 항목의 임시안 (확정 정책 아님). */
    public record Provisional(int minigameStepTicks, long rewardRetryMillis, String policeAlertPermission) {
        public Provisional {
            if (minigameStepTicks < 1 || rewardRetryMillis < 1000) {
                throw new IllegalArgumentException("미니게임 간격은 1틱, 재시도 간격은 1초 이상이어야 합니다");
            }
        }
    }

    /** 시설 종류 하나(자판기)의 설정. */
    public record Site(ProfessionalGrade requiredGrade, String lockpickItem, Facility.Timing timing, long omenMillis,
                       long reportMillis, long reduceOnFail, long reduceMin, long reduceMax, int xpSuccess, int xpFailure,
                       String rewardItem, int rewardAmount, long rewardDelayMillis, String regeneratingMessage) {
        public Site {
            if (reduceMin < 0 || reduceMax < reduceMin || reduceOnFail < 0) {
                throw new IllegalArgumentException("신고시간 감소 값이 잘못되었습니다");
            }
            if (xpSuccess < 0 || xpFailure < 0 || rewardAmount < 1 || rewardDelayMillis < 0 || omenMillis < 0 || reportMillis < 0) {
                throw new IllegalArgumentException("경험치·보상·흉조·신고 값은 0 이상이어야 합니다");
            }
        }
    }

    public static TheftSettings load(ConfigurationSection root) {
        var theft = section(root, "theft");
        var success = section(theft, "success");
        var odds = new TheftOdds(number(success, "base"), number(success, "step"));
        long lockpick = seconds(section(theft, "lockpick"), "seconds");
        var provisional = section(theft, "provisional");
        return new TheftSettings(odds, lockpick, site(section(theft, "vending")), new Provisional(
                (int) whole(provisional, "minigame-step-ticks"), seconds(provisional, "reward-retry-seconds"),
                text(provisional, "police-alert-permission")));
    }

    private static Site site(ConfigurationSection s) {
        var reduce = section(s, "report-reduce-success");
        var xp = section(s, "xp");
        var reward = section(s, "reward");
        var timing = new Facility.Timing(minutes(s, "open-minutes"), minutes(s, "regenerate-minutes"), (int) whole(s, "chances"));
        return new Site(ProfessionalGrade.ofCode(text(s, "required-grade")), text(s, "lockpick-item"), timing,
                minutes(s, "omen-minutes"), seconds(s, "report-seconds"), seconds(s, "report-reduce-fail"),
                seconds(reduce, "min"), seconds(reduce, "max"), (int) whole(xp, "success"), (int) whole(xp, "failure"),
                text(reward, "item"), (int) whole(reward, "amount"), minutes(reward, "delay-minutes"),
                s.getString("regenerating-message", ""));
    }

    private static ConfigurationSection section(ConfigurationSection parent, String key) {
        var section = parent.getConfigurationSection(key);
        if (section == null) {
            throw new IllegalArgumentException(path(parent, key) + "가 필요합니다");
        }
        return section;
    }

    private static String text(ConfigurationSection s, String key) {
        var value = s.getString(key, "");
        if (value.isBlank()) {
            throw new IllegalArgumentException(path(s, key) + "가 필요합니다");
        }
        return value;
    }

    private static double number(ConfigurationSection s, String key) {
        if (!(s.get(key) instanceof Number n)) {
            throw new IllegalArgumentException(path(s, key) + "는 숫자여야 합니다: " + s.get(key));
        }
        return n.doubleValue();
    }

    private static long whole(ConfigurationSection s, String key) {
        if (!(s.get(key) instanceof Integer || s.get(key) instanceof Long) || ((Number) s.get(key)).longValue() < 0) {
            throw new IllegalArgumentException(path(s, key) + "는 0 이상의 정수여야 합니다: " + s.get(key));
        }
        return ((Number) s.get(key)).longValue();
    }

    private static long seconds(ConfigurationSection s, String key) {
        return whole(s, key) * 1000;
    }

    private static long minutes(ConfigurationSection s, String key) {
        return whole(s, key) * 60_000;
    }

    private static String path(ConfigurationSection s, String key) {
        return s.getCurrentPath().isEmpty() ? key : s.getCurrentPath() + "." + key;
    }
}
