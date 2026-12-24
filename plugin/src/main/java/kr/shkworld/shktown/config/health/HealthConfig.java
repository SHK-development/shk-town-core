package kr.shkworld.shktown.config.health;

import kr.shkworld.shktown.core.health.BloodRules;
import kr.shkworld.shktown.core.health.FaintRules;
import kr.shkworld.shktown.core.health.HealRule;
import kr.shkworld.shktown.core.health.HealthRules;
import kr.shkworld.shktown.core.health.HealthRules.FaintBlock;
import kr.shkworld.shktown.core.health.NaturalRegen;
import kr.shkworld.shktown.core.health.WeaponDamage;
import kr.shkworld.shktown.core.navigation.NavDestinations;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * health.yml (POLICIES-POL-048). 잘못된 값은 예외로 알린다 (기동 로그, 체력 규칙만 끈다).
 *
 * @param hospitals      병원 위치 (설정 순서)
 * @param hospitalName   내비 목록에 보일 병원 이름
 * @param fallbackHospitalWorld 죽은 월드에 병원이 없을 때 대신 쓸 병원의 월드 (빈 문자열이면 쓰지 않는다)
 * @param blood          다칠 때 피가 튀는 효과
 * @param faintCommands  기절 중에도 쓸 수 있는 명령 이름 (소문자)
 * @param penaltyPercent 사망 페널티: 보유 돈의 몇 %를 잃는가 (0~100, [임시] 5)
 */
public record HealthConfig(HealthRules rules, BloodRules blood, List<Spot> hospitals, String hospitalName, String fallbackHospitalWorld,
                           java.math.BigDecimal penaltyPercent, Set<String> faintCommands) {
    /** 119 신고와 운영자의 체력 명령. 현장 설정에 줄이 없으면 이 값을 쓴다. */
    private static final List<String> FAINT_COMMANDS = List.of("119", "shkvitals");

    /** 월드 이름과 좌표. 월드는 쓸 때 찾는다 (기동 순서와 무관하게). */
    public record Spot(String world, double x, double y, double z, float yaw, float pitch) {
        static Spot parse(String text, java.util.function.UnaryOperator<String> realWorld) {
            var parts = text.split(",");
            if (parts.length != 4 && parts.length != 6) {
                throw new IllegalArgumentException("health.yml death.hospitals 형식은 \"월드,x,y,z[,yaw,pitch]\"입니다: " + text);
            }
            try {
                return new Spot(realWorld.apply(parts[0].trim()), Double.parseDouble(parts[1].trim()), Double.parseDouble(parts[2].trim()),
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
        faintCommands = Set.copyOf(faintCommands);
        fallbackHospitalWorld = fallbackHospitalWorld.trim();
        if (penaltyPercent.signum() < 0 || penaltyPercent.compareTo(java.math.BigDecimal.valueOf(100)) > 0) {
            throw new IllegalArgumentException("health.yml death.penalty-percent는 0~100이어야 합니다: " + penaltyPercent);
        }
    }

    /** 병원을 내비 목적지로 (형식은 navigation.yml 항목). 여러 곳이면 한 묶음이라 목록에는 가까운 병원만 나온다. */
    public List<Map<String, Object>> navEntries() {
        var result = new ArrayList<Map<String, Object>>();
        for (var spot : hospitals) {
            var id = result.isEmpty() ? "hospital" : "hospital_" + (result.size() + 1);
            result.add(Map.of("id", id, "name", hospitalName, "category", "public", "world", spot.world(), "x", spot.x(), "y", spot.y(),
                    "z", spot.z(), NavDestinations.GROUPS, List.of(Map.of("id", "hospital", "name", hospitalName))));
        }
        return result;
    }

    public static HealthConfig load(ConfigurationSection config) {
        return load(config, java.util.function.UnaryOperator.identity());
    }

    /** @param realWorld 병원 월드의 논리 이름(locations.yml worlds:)을 실제 월드 이름으로 바꾼다 (POL-102) */
    public static HealthConfig load(ConfigurationSection config, java.util.function.UnaryOperator<String> realWorld) {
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
        var rules = new HealthRules(max, config.getDouble("damage-scale", 5), naturalRegen(config),
                new FaintRules(config.getDouble("faint.health", 20),
                        minutes(config.getDouble("faint.minutes-with-medics", 10)),
                        minutes(config.getDouble("faint.minutes-without-medics", 5)),
                        Math.round(config.getDouble("faint.min-grace-seconds", 60) * 1000)),
                config.getDouble("death.revive-health", 100), blocks, heals, weapons(config));
        var hospitals = new ArrayList<Spot>();
        for (var text : config.getStringList("death.hospitals")) {
            hospitals.add(Spot.parse(text, realWorld));
        }
        var penalty = new java.math.BigDecimal(config.getString("death.penalty-percent", "5").trim());
        var faintCommands = new HashSet<String>();
        for (var name : config.isList("faint.allowed-commands") ? config.getStringList("faint.allowed-commands") : FAINT_COMMANDS) {
            faintCommands.add(name.trim().toLowerCase(Locale.ROOT));
        }
        var fallback = config.getString("death.fallback-hospital-world", "").trim();
        return new HealthConfig(rules, blood(config), hospitals, config.getString("death.hospital-name", "병원"),
                fallback.isEmpty() ? "" : realWorld.apply(fallback), penalty, faintCommands);
    }

    private static BloodRules blood(ConfigurationSection config) {
        if (!config.getBoolean("blood.enabled", false)) {
            return BloodRules.OFF;
        }
        var causes = new HashSet<String>();
        for (var cause : config.getStringList("blood.causes")) {
            try {
                DamageCause.valueOf(cause.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException error) {
                throw new IllegalArgumentException("health.yml blood.causes의 알 수 없는 피해 원인: " + cause, error);
            }
            causes.add(cause.toLowerCase(Locale.ROOT));
        }
        return new BloodRules(causes, config.getInt("blood.min", 6), config.getDouble("blood.per-damage", 0.4),
                config.getInt("blood.max", 30), (int) Math.round(config.getDouble("blood.interval-seconds", 0.25) * 20));
    }

    /** 자연 회복 (VITAL-REQ-004). 옛 형식(cap-ratio·per-second·vital)은 조용히 무시하지 않고 알린다. */
    private static NaturalRegen naturalRegen(ConfigurationSection config) {
        var section = config.getConfigurationSection("natural-regen");
        if (section != null) {
            for (var key : section.getKeys(false)) {
                if (!REGEN_KEYS.contains(key)) {
                    throw new IllegalArgumentException("health.yml natural-regen의 알 수 없는 항목: " + key
                            + " (옛 형식이면 vitals, min-vital, cap, amount, interval-seconds로 바꾸세요)");
                }
            }
        }
        return new NaturalRegen(config.getStringList("natural-regen.vitals"), config.getInt("natural-regen.min-vital", 80),
                config.getDouble("natural-regen.cap", 30), config.getDouble("natural-regen.amount", 1),
                config.getInt("natural-regen.interval-seconds", 10));
    }

    private static final java.util.Set<String> REGEN_KEYS =
            java.util.Set.of("vitals", "min-vital", "cap", "amount", "interval-seconds");

    /** 무기별 1타 피해 표 (VITAL-REQ-001). 전투 연결은 아이템이 확정된 뒤다. */
    private static WeaponDamage weapons(ConfigurationSection config) {
        var table = new LinkedHashMap<String, Double>();
        var section = config.getConfigurationSection("weapon-damage");
        if (section != null) {
            for (var key : section.getKeys(false)) {
                if (!section.isDouble(key) && !section.isInt(key)) {
                    throw new IllegalArgumentException("health.yml weapon-damage." + key + "는 숫자여야 합니다");
                }
                table.put(key, section.getDouble(key));
            }
        }
        return new WeaponDamage(table, config.getDouble("attack-interval-seconds", 0.5));
    }

    private static long minutes(double value) {
        return Math.round(value * 60_000);
    }
}
