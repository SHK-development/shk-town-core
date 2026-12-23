package kr.shkworld.shktown.config.civil;

import kr.shkworld.shktown.core.civil.CivilRules;
import kr.shkworld.shktown.core.civil.CivilRules.Agency;
import kr.shkworld.shktown.core.civil.CivilRules.Duty;
import kr.shkworld.shktown.core.civil.CivilRules.Rank;
import kr.shkworld.shktown.core.civil.PoliceRules;
import kr.shkworld.shktown.core.civil.PoliceTools;
import org.bukkit.configuration.ConfigurationSection;

import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** {@code civil-service.yml} → {@link CivilRules}. 잘못된 값은 {@link IllegalArgumentException}. */
public final class CivilConfig {
    public static final ZoneId ZONE = ZoneId.of("Asia/Seoul");

    private CivilConfig() {}

    public static CivilRules parse(ConfigurationSection yaml) {
        int afk = yaml.getInt("afk-minutes", 5);
        var defaults = yaml.getConfigurationSection("defaults");
        var agencies = new LinkedHashMap<String, Agency>();
        var police = police(yaml);
        var section = yaml.getConfigurationSection("agencies");
        if (section != null) {
            for (var id : section.getKeys(false)) {
                var node = section.getConfigurationSection(id);
                if (node == null) {
                    throw new IllegalArgumentException("agencies." + id + "가 섹션이 아닙니다");
                }
                agencies.put(id, agency(id, node, defaults, id.equals(police.agency()) ? police.equipment().items() : Set.of()));
            }
        }
        return new CivilRules(agencies, Duration.ofMinutes(afk), ZONE);
    }

    private static Agency agency(String id, ConfigurationSection node, ConfigurationSection defaults, Set<String> headKeptItems) {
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
        return new Agency(id, node.getString("name", id), ranks, duty == null ? Optional.empty() : Optional.of(duty(id, duty, defaults, headKeptItems)));
    }

    private static Duty duty(String id, ConfigurationSection duty, ConfigurationSection defaults, Set<String> headKeptItems) {
        var fund = duty.getConfigurationSection("fund");
        if (fund == null) {
            throw new IllegalArgumentException("agencies." + id + ".duty.fund가 없습니다");
        }
        // 경찰 장비는 퇴근하면 일반 경찰에게서 회수한다 (CIVIL-REQ-027). 기관장은 무기고 사이에서 운반하므로 지닌다.
        var offDutyItems = new LinkedHashSet<>(duty.getStringList("off-duty-items"));
        offDutyItems.addAll(headKeptItems);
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
                List.copyOf(offDutyItems),
                duty.getBoolean("own-inventory-only", false),
                duty.getBoolean("head-keeps-items", false),
                headKeptItems,
                duty.getInt("overtime-approval-free-grade", 0));
    }

    /** {@code police} 구역 (CIVIL-REQ-025·027·028·029). 구역이나 값이 없으면 {@link PoliceRules#defaults()}와 같다. */
    /** {@code police.teleport} (CIVIL-REQ-024·026). 잘못된 값의 경고를 {@code warnings}에 모은다. */
    public static kr.shkworld.shktown.core.civil.PoliceTeleport.Config policeTeleport(ConfigurationSection yaml,
                                                                                    java.util.List<String> warnings) {
        var node = yaml.getConfigurationSection("police.teleport");
        return kr.shkworld.shktown.core.civil.PoliceTeleport.parse(node == null ? java.util.Map.of() : node.getValues(false),
                warnings);
    }

    /** {@code police.gear} (CIVIL-REQ-023). 잘못된 장비는 {@code warnings}에 남기고 뺀다. */
    public static kr.shkworld.shktown.core.civil.PoliceGear.Config policeGear(ConfigurationSection yaml,
                                                                            java.util.List<String> warnings) {
        var node = yaml.getConfigurationSection("police.gear");
        var values = new java.util.LinkedHashMap<String, Object>();
        if (node != null) {
            values.putAll(node.getValues(false));
            var items = node.getConfigurationSection("items");
            if (items != null) {
                var entries = new java.util.LinkedHashMap<String, Object>();
                for (var id : items.getKeys(false)) {
                    var entry = items.getConfigurationSection(id);
                    entries.put(id, entry == null ? items.get(id) : entry.getValues(false));
                }
                values.put("items", entries);
            }
        }
        return kr.shkworld.shktown.core.civil.PoliceGear.parse(values, warnings);
    }

    public static PoliceRules police(ConfigurationSection yaml) {
        var base = PoliceRules.defaults();
        var node = yaml.getConfigurationSection("police");
        if (node == null) {
            return base;
        }
        var sprint = node.getConfigurationSection("sprint");
        var equipment = node.getConfigurationSection("equipment");
        var armory = node.getConfigurationSection("emergency-armory");
        var crime = node.getConfigurationSection("system-crime");
        var s = base.sprint();
        var e = base.equipment();
        var a = base.emergencyArmory();
        var c = base.systemCrime();
        return new PoliceRules(node.getString("agency", base.agency()),
                sprint == null ? s : new PoliceRules.Sprint(sprint.getString("effect", s.effect()),
                        sprint.getInt("amplifier", s.amplifier()), sprint.getInt("seconds", s.seconds()),
                        sprint.getInt("cooldown-seconds", s.cooldownSeconds()), sprint.getInt("taps", s.taps()),
                        sprint.getLong("tap-window-ms", s.tapWindowMs())),
                equipment == null ? e : new PoliceRules.Equipment(new LinkedHashSet<>(equipment.getStringList("items")),
                        equipment.getStringList("armories"), equipment.getBoolean("kick-chief", e.kickChief())),
                armory == null ? a : new PoliceRules.EmergencyArmory(armory.getString("required-level", a.requiredLevel()),
                        armory.getInt("max-grade", a.maxGrade())),
                crime == null ? c : new PoliceRules.SystemCrime(crime.getInt("min-on-duty", c.minOnDuty())),
                node.getBoolean("clock-at-hq", base.clockAtHq()));
    }

    /** 전기충격기, 테이저건, 수갑 ({@code police.tools}). 빠진 값은 기본값을 쓴다. */
    public static PoliceTools policeTools(ConfigurationSection yaml) {
        var base = PoliceTools.defaults();
        var root = "police.tools.";
        var stun = base.stunGun();
        var taser = base.taser();
        var cuff = base.handcuff();
        return new PoliceTools(yaml.getInt(root + "cooldown-seconds", base.cooldownSeconds()),
                yaml.getInt(root + "helpless-seconds", base.helplessSeconds()),
                new PoliceTools.StunGun(yaml.getString(root + "stun-gun.item", stun.item()),
                        yaml.getDouble(root + "stun-gun.range", stun.range()), yaml.getInt(root + "stun-gun.uses", stun.uses())),
                new PoliceTools.Taser(yaml.getString(root + "taser.item", taser.item()),
                        yaml.getString(root + "taser.cartridge", taser.cartridge()),
                        yaml.getDouble(root + "taser.range", taser.range()), yaml.getDouble(root + "taser.speed", taser.speed())),
                new PoliceTools.Handcuff(yaml.getString(root + "handcuff.item", cuff.item()),
                        yaml.getInt(root + "handcuff.hold-seconds", cuff.holdSeconds()),
                        yaml.isList(root + "handcuff.confiscate") ? yaml.getStringList(root + "handcuff.confiscate")
                                : cuff.confiscate()));
    }

    private static int value(ConfigurationSection defaults, String key, int fallback) {
        return defaults == null ? fallback : defaults.getInt(key, fallback);
    }
}
