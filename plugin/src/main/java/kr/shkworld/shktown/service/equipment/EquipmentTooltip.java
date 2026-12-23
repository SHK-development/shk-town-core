package kr.shkworld.shktown.service.equipment;

import kr.shkworld.shktown.config.equipment.EquipmentConfig;
import kr.shkworld.shktown.core.equipment.EquipCategory;
import kr.shkworld.shktown.core.equipment.EquipOption;
import kr.shkworld.shktown.core.vitals.BuffEffect;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.equipment.EquipmentItems.Gear;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.format.TextDecoration;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;

/** 장비 설명 줄과 효과 표기 (EQUIP-REQ-013). 문구는 messages.yml의 equipment·buff-name에 있다. */
public final class EquipmentTooltip {
    private final Messages messages;
    private final Supplier<EquipmentConfig> config;

    EquipmentTooltip(Messages messages, Supplier<EquipmentConfig> config) {
        this.messages = messages;
        this.config = config;
    }

    List<Component> lines(Gear gear) {
        var type = gear.type();
        var state = gear.state();
        var lines = new ArrayList<Component>();
        lines.add(messages.get("equipment.line-slot", "slots", EquipmentService.labels(type.slots()),
                "category", category(type.category())));
        lines.add(messages.get("equipment.line-base", "buffs", buffs(type.buffs())));
        if (type.durable()) {
            lines.add(option("equipment.line-enchant", state.enchant(), name(config.get().enchants(), state.enchant())));
            lines.add(option("equipment.line-mod", state.mod(), name(config.get().mods(), state.mod())));
            lines.add(messages.get(state.durability() <= 1 ? "equipment.line-durability-low" : "equipment.line-durability",
                    "now", state.durability(), "max", state.max()));
            if (state.broken()) {
                lines.add(messages.get("equipment.line-broken"));
                lines.add(messages.get(state.revivable() ? "equipment.line-revivable" : "equipment.line-dead"));
            } else if (state.durability() == 1) {
                lines.add(messages.get("equipment.line-last"));
            }
        }
        return lines.stream().map(line -> line.decoration(TextDecoration.ITALIC, false)).toList();
    }

    Component brokenName(String item) {
        return messages.get("equipment.broken-name", "item", item).decoration(TextDecoration.ITALIC, false);
    }

    public Component category(EquipCategory category) {
        return messages.get("equipment.category." + category.name().toLowerCase(Locale.ROOT));
    }

    private Component option(String key, EquipOption option, String name) {
        return messages.get(key, "option", option == null ? messages.get("equipment.none")
                : messages.get("equipment.option", "name", name, "buffs", buffs(option.buffs())));
    }

    /** 목록에서 지운 인첸트·개조서는 ID를 그대로 보여 준다. */
    private static String name(Map<String, ?> list, EquipOption option) {
        if (option == null) {
            return "";
        }
        return switch (list.get(option.id())) {
            case EquipmentConfig.Enchant enchant -> enchant.name();
            case EquipmentConfig.Mod mod -> mod.name();
            case null, default -> option.id();
        };
    }

    /** "최대 체력 +5HP, 이동속도 +0.01". 없으면 "없음". */
    public Component buffs(Map<BuffEffect, Double> buffs) {
        var parts = each(buffs);
        return parts.isEmpty() ? messages.get("equipment.none")
                : Component.join(JoinConfiguration.separator(Component.text(", ")), parts);
    }

    /** 효과마다 한 줄. */
    public List<Component> each(Map<BuffEffect, Double> buffs) {
        var parts = new ArrayList<Component>();
        new TreeMap<>(buffs).forEach((effect, value) -> {
            if (value != 0) {
                parts.add(messages.get("buff-name." + effect.name().toLowerCase(Locale.ROOT),
                        "up", (value > 0 ? "+" : "-") + number(value), "down", (value > 0 ? "-" : "+") + number(value)));
            }
        });
        return parts;
    }

    /** 부호 없이, 필요 없는 0을 뗀 수. */
    public static String number(double value) {
        return new BigDecimal(String.valueOf(Math.abs(value))).setScale(4, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }
}
