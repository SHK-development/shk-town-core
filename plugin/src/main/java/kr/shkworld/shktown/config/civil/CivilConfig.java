package kr.shkworld.shktown.config.civil;

import kr.shkworld.shktown.core.civil.CivilRules;
import kr.shkworld.shktown.core.civil.CivilRules.Agency;
import kr.shkworld.shktown.core.civil.CivilRules.Duty;
import kr.shkworld.shktown.core.civil.CivilRules.Rank;
import org.bukkit.configuration.ConfigurationSection;

import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Optional;

/** {@code civil-service.yml} → {@link CivilRules}. 잘못된 값은 {@link IllegalArgumentException}. */
public final class CivilConfig {
    public static final ZoneId ZONE = ZoneId.of("Asia/Seoul");

    private CivilConfig() {}

    public static CivilRules parse(ConfigurationSection yaml) {
        int afk = yaml.getInt("afk-minutes", 5);
        var defaults = yaml.getConfigurationSection("defaults");
        var agencies = new LinkedHashMap<String, Agency>();
        var section = yaml.getConfigurationSection("agencies");
        if (section != null) {
            for (var id : section.getKeys(false)) {
                var node = section.getConfigurationSection(id);
                if (node == null) {
                    throw new IllegalArgumentException("agencies." + id + "가 섹션이 아닙니다");
                }
                agencies.put(id, agency(id, node, defaults));
            }
        }
        return new CivilRules(agencies, Duration.ofMinutes(afk), ZONE);
    }

    private static Agency agency(String id, ConfigurationSection node, ConfigurationSection defaults) {
        var ranks = new ArrayList<Rank>();
        var rankSection = node.getConfigurationSection("ranks");
        if (rankSection == null) {
            throw new IllegalArgumentException("agencies." + id + ".ranks가 없습니다");
        }
        for (var code : rankSection.getKeys(false)) {
            var rank = rankSection.getConfigurationSection(code);
            if (rank == null) {
                throw new IllegalArgumentException("agencies." + id + ".ranks." + code + "가 섹션이 아닙니다");
            }
            ranks.add(new Rank(code, rank.getString("name", code), rank.getInt("grade", -1), rank.getLong("pay", 0),
                    rank.getInt("quota", 0)));
        }
        var duty = node.getConfigurationSection("duty");
        return new Agency(id, node.getString("name", id), ranks, duty == null ? Optional.empty() : Optional.of(duty(id, duty, defaults)));
    }

    private static Duty duty(String id, ConfigurationSection duty, ConfigurationSection defaults) {
        var fund = duty.getConfigurationSection("fund");
        if (fund == null) {
            throw new IllegalArgumentException("agencies." + id + ".duty.fund가 없습니다");
        }
        return new Duty(
                duty.getInt("basic-hours", value(defaults, "basic-hours", 3)),
                duty.getInt("overtime-hours", value(defaults, "overtime-hours", 3)),
                duty.getLong("overtime-pay", value(defaults, "overtime-pay", 50_000)),
                duty.getInt("tax-percent", value(defaults, "tax-percent", 10)),
                duty.getBoolean("afk-clocks-out", false),
                Duration.ofMinutes(duty.getLong("disconnect-grace-minutes", 0)),
                duty.getBoolean("overtime-approval", true),
                duty.getInt("min-cap", value(defaults, "min-cap", 3)),
                fund.getString("account"),
                fund.getString("name", id),
                new HashSet<>(duty.getStringList("managers")),
                new HashSet<>(duty.getStringList("approvers")),
                new HashSet<>(duty.getStringList("afk-notify")),
                duty.getStringList("off-duty-items"),
                duty.getBoolean("own-inventory-only", false),
                duty.getBoolean("head-keeps-items", false));
    }

    private static int value(ConfigurationSection defaults, String key, int fallback) {
        return defaults == null ? fallback : defaults.getInt(key, fallback);
    }
}
