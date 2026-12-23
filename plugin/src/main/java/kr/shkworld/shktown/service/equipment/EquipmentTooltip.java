package kr.shkworld.shktown.service.equipment;

import kr.shkworld.shktown.config.equipment.EnchantModConfig;
import kr.shkworld.shktown.core.equipment.BuffRange;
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
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Supplier;

/** 장비 설명 줄과 효과 표기 (EQUIP-REQ-013). 문구는 messages.yml의 equipment·buff-name에 있다. */
public final class EquipmentTooltip {
    private final Messages messages;
    private final Supplier<EnchantModConfig> options;

    EquipmentTooltip(Messages messages, Supplier<EnchantModConfig> options) {
        this.messages = messages;
        this.options = options;
    }

    List<Component> lines(Gear gear) {
        var type = gear.type();
        var state = gear.state();
        var lines = new ArrayList<Component>();
        if (!gear.handheld()) {
            lines.add(messages.get("equipment.line-slot", "slots", EquipmentService.labels(type.slots()),
                    "category", category(type.category())));
        }
        if (!type.buffs().isEmpty()) {
            lines.add(messages.get("equipment.line-base", "buffs", buffs(type.buffs())));
        }
        if (type.durable()) {
            // 개조는 빨간색, 인첸트는 파란색 (ENCH-REQ-013·027)
            effects(state.mod()).forEach(effect -> lines.add(mod(effect)));
            effects(state.enchant()).forEach(effect -> lines.add(enchant(effect)));
        }
        if (type.durable() && !gear.handheld()) { // 휴대 장비의 내구도 줄은 도구 수리가 적는다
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

    private List<Component> effects(EquipOption option) {
        return option == null ? List.of() : each(option.buffs());
    }

    /** 인첸트의 색을 입힌다. */
    public Component enchant(Component text) {
        return messages.get("scroll.color-enchant", "text", text);
    }

    /** 개조의 색을 입힌다. */
    public Component mod(Component text) {
        return messages.get("scroll.color-mod", "text", text);
    }

    /**
     * 개조 수식어와 파괴 표시를 붙인 이름. 둘 다 없으면 비어 있고 아이템의 원래 이름을 쓴다 (ENCH-REQ-005·027).
     *
     * @param original 색까지 있는 원래 이름. 여기에 붙이므로 다시 개조해도 전의 수식어나 색이 남지 않는다
     */
    Optional<Component> name(Gear gear, Component original, String plain) {
        var prefix = Optional.ofNullable(gear.state().mod()).flatMap(mod -> options.get().modName(mod));
        if (prefix.isEmpty() && !gear.ruined()) {
            return Optional.empty();
        }
        var name = gear.ruined()
                ? messages.get("equipment.broken-name", "item", prefix.map(word -> word + " " + plain).orElse(plain))
                : messages.get("equipment.modded-name", "prefix", mod(Component.text(prefix.get())), "item", original);
        return Optional.of(name.decoration(TextDecoration.ITALIC, false));
    }

    public Component category(EquipCategory category) {
        return messages.get("equipment.category." + category.name().toLowerCase(Locale.ROOT));
    }

    /** 붙이기 전의 범위: "이동속도 +0.002~0.004", "채광 작업시간 -0.5~1.5%". */
    public Component range(BuffEffect effect, BuffRange range) {
        double min = range.min().doubleValue();
        double max = range.max().doubleValue();
        boolean penalty = max < 0;
        var text = range.fixed() ? number(max) : penalty ? number(max) + "~" + number(min) : number(min) + "~" + number(max);
        return messages.get("buff-name." + effect.name().toLowerCase(Locale.ROOT),
                "up", (penalty ? "-" : "+") + text, "down", (penalty ? "+" : "-") + text);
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
