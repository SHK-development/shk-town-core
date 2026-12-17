package kr.shkworld.shktown.config.health;

import kr.shkworld.shktown.core.health.FaintRules;
import kr.shkworld.shktown.core.health.HealRule;
import kr.shkworld.shktown.core.health.HealthRules;
import kr.shkworld.shktown.core.health.HealthRules.FaintBlock;
import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

/**
 * health.yml (POLICIES-POL-048). 잘못된 값은 예외로 알린다 (기동 로그, 체력 규칙만 끈다).
 *
 * @param hospitals      병원 위치 (설정 순서)
 * @param penaltyPercent 사망 페널티: 보유 돈의 몇 %를 잃는가 (0~100, [임시] 5)
 */
public record HealthConfig(HealthRules rules, List<Spot> hospitals, java.math.BigDecimal penaltyPercent) {
    /** 월드 이름과 좌표. 월드는 쓸 때 찾는다 (기동 순서와 무관하게). */
    public record Spot(String world, double x, double y, double z, float yaw, float pitch) {
        static Spot parse(String text) {
            var parts = text.split(",");
            if (parts.length != 4 && parts.length != 6) {
                throw new IllegalArgumentException("health.yml death.hospitals 형식은 \"월드,x,y,z[,yaw,pitch]\"입니다: " + text);
            }
            try {
                return new Spot(parts[0].trim(), Double.parseDouble(parts[1].trim()), Double.parseDouble(parts[2].trim()),
                        Double.parseDouble(parts[3].trim()),
                        parts.length == 6 ? Float.parseFloat(parts[4].trim()) : 0f,
                        parts.length == 6 ? Float.parseFloat(parts[5].trim()) : 0f);
            } catch (NumberFormatException error) {
                throw new IllegalArgumentException("health.yml death.hospitals 좌표가 숫자가 아닙니다: " + text, error);
            }
        }
    }

    public HealthConfig {
        hospitals = List.copyOf(hospitals);
        if (penaltyPercent.signum() < 0 || penaltyPercent.compareTo(java.math.BigDecimal.valueOf(100)) > 0) {
            throw new IllegalArgumentException("health.yml death.penalty-percent는 0~100이어야 합니다: " + penaltyPercent);
        }
    }

    public static HealthConfig load(ConfigurationSection config) {
        int max = config.getInt("max", 100);
        var blocks = EnumSet.noneOf(FaintBlock.class);
        var block = config.getConfigurationSection("faint.block");
        if (block != null) {
            for (var key : block.getKeys(false)) {
                FaintBlock kind;
                try {
                    kind = FaintBlock.valueOf(key.toUpperCase(Locale.ROOT).replace('-', '_'));
                } catch (IllegalArgumentException error) {
                    throw new IllegalArgumentException("health.yml faint.block의 알 수 없는 항목: " + key
                            + " (chat, move, attack, work, item-use)", error);
                }
                if (block.getBoolean(key)) {
                    blocks.add(kind);
                }
            }
        }
        var heals = new LinkedHashMap<String, HealRule>();
        var healSection = config.getConfigurationSection("heals");
        if (healSection != null) {
            for (var key : healSection.getKeys(false)) {
                heals.put(key, new HealRule(healSection.getDouble(key + ".cap-ratio"), healSection.getDouble(key + ".total"),
                        healSection.getInt(key + ".seconds")));
            }
        }
        var rules = new HealthRules(max, config.getDouble("damage-scale", 5),
                new HealRule(config.getDouble("natural-regen.cap-ratio", 0.3), -1, 0),
                config.getDouble("natural-regen.per-second", 0.2), config.getString("natural-regen.vital", "hunger"),
                new FaintRules(config.getDouble("faint.health", 20),
                        minutes(config.getDouble("faint.minutes-with-medics", 10)),
                        minutes(config.getDouble("faint.minutes-without-medics", 5)),
                        Math.round(config.getDouble("faint.min-grace-seconds", 60) * 1000)),
                config.getDouble("death.revive-health", 30), blocks, heals);
        var hospitals = new ArrayList<Spot>();
        for (var text : config.getStringList("death.hospitals")) {
            hospitals.add(Spot.parse(text));
        }
        var penalty = new java.math.BigDecimal(config.getString("death.penalty-percent", "5").trim());
        return new HealthConfig(rules, hospitals, penalty);
    }

    private static long minutes(double value) {
        return Math.round(value * 60_000);
    }
}
