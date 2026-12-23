package kr.shkworld.shktown.service.repair;

import kr.shkworld.shktown.core.repair.AgencyEquipment;
import kr.shkworld.shktown.core.repair.RepairResolution;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 수리 대상 장비의 내구도·누적 성공 횟수 읽기·쓰기 (repair.md 1.4, 1.5). 내구도는 바닐라 Damageable을 그대로 쓴다:
 * 남은 내구도 = 최대 - 피해, 피해가 최대 이상이면 고장(내구도 0)이다. 누적 성공 횟수는 PDC {@code shktown:repair_count}이며
 * 아이템에 붙어 다니므로 거래·창고·재접속 뒤에도 유지된다 (REPAIR-REQ-034).
 *
 * <p>툴팁 줄(내구도·누적 성공·고장)은 이 클래스가 하나로 관리한다: 기존 줄을 지우고 끝에 다시 붙이므로 중복되지 않는다.
 */
public final class RepairItems {
    static final NamespacedKey COUNT = new NamespacedKey("shktown", "repair_count");
    /** 최대 내구도가 0까지 줄어 수리할 수 없는 도구. 바닐라 최대 내구도는 1보다 작을 수 없어 따로 적는다 (ENCH-REQ-031) */
    private static final NamespacedKey RUINED = new NamespacedKey("shktown", "ruined");
    static final NamespacedKey AGENCY = new NamespacedKey("shktown", "agency");

    private static final Pattern DURABILITY_LINE = Pattern.compile("^내구도 \\d+ / \\d+$");
    private static final Pattern COUNT_LINE = Pattern.compile("^누적 수리 성공 \\d+회$");
    private static final String BROKEN_LINE = "고장 · 수리 필요";
    private static final String RUINED_LINE = "파괴됨 · 수리할 수 없음";

    private RepairItems() {}

    /**
     * 장비의 현재 상태.
     *
     * @param customId 교환·판정용 CraftEngine ID, 바닐라면 빈 문자열
     * @param agency   소속 기관 ID, 일반 장비면 null
     */
    public record Gear(String customId, String agency, long durability, long max, long count) {
        public boolean broken() {
            return durability <= 0;
        }
    }

    /** 내구도가 있는 아이템의 상태. 내구도가 없거나 부서지지 않는 아이템이면 비어 있다. */
    public static Optional<Gear> read(ItemStack item, AgencyEquipment equipment) {
        if (item == null || item.isEmpty() || !(item.getItemMeta() instanceof Damageable meta) || meta.isUnbreakable()) {
            return Optional.empty();
        }
        long max = maxOf(item, meta);
        if (max <= 0) {
            return Optional.empty();
        }
        var data = meta.getPersistentDataContainer();
        long count = Math.max(0, data.getOrDefault(COUNT, PersistentDataType.LONG, 0L));
        var id = CustomItems.id(item);
        var marker = data.get(AGENCY, PersistentDataType.STRING);
        var agency = equipment.agencyOf(id.isEmpty() ? null : id, marker).orElse(null);
        return Optional.of(new Gear(id, agency, Math.max(0, max - meta.getDamage()), max, count));
    }

    /** 고장 난 장비인가: 피해가 최대 내구도 이상. 바닐라 아이템은 그 순간 부서지므로 CraftEngine 장비만 해당한다. */
    public static boolean broken(ItemStack item) {
        if (item == null || item.isEmpty() || !(item.getItemMeta() instanceof Damageable meta) || meta.isUnbreakable()) {
            return false;
        }
        long max = maxOf(item, meta);
        return max > 0 && meta.getDamage() >= max || ruined(meta);
    }

    /** 도구의 남은 내구도와 최대 내구도. */
    public record Durability(int now, int max) {}

    /** 내구도가 없거나 부서지지 않는 아이템이면 비어 있다. 수리할 수 없게 된 도구는 0/0이다. */
    public static Optional<Durability> durability(ItemStack item) {
        if (!(item.getItemMeta() instanceof Damageable meta) || meta.isUnbreakable()) {
            return Optional.empty();
        }
        int max = (int) maxOf(item, meta);
        return max > 0 || ruined(meta) ? Optional.of(new Durability(Math.max(0, max - meta.getDamage()), max)) : Optional.empty();
    }

    /** 남은 내구도와 최대 내구도를 쓰고 설명 줄을 맞춘다. */
    public static void durability(ItemStack item, int now, int max) {
        item.editMeta(Damageable.class, meta -> {
            if (max < 1) {
                meta.getPersistentDataContainer().set(RUINED, PersistentDataType.BOOLEAN, true);
                meta.setMaxDamage(1);
                meta.setDamage(1);
                return;
            }
            if (max != maxOf(item, meta)) {
                meta.setMaxDamage(max);
            }
            meta.setDamage(max - now);
        });
        refreshLore(item);
    }

    private static boolean ruined(Damageable meta) {
        return meta.getPersistentDataContainer().has(RUINED);
    }

    /**
     * 쓰다 닳은 장비인가: 내구도가 줄었거나 수리한 적이 있다(최대 내구도·누적 횟수가 새것과 다르다). 기관 창고가 이런 물품은 개수가
     * 아니라 아이템째 보관한다 (개발자 결정 ⑨, 2026-12-18).
     */
    public static boolean worn(ItemStack item) {
        if (item == null || item.isEmpty() || !(item.getItemMeta() instanceof Damageable meta) || meta.isUnbreakable()
                || maxOf(item, meta) <= 0) {
            return false;
        }
        return meta.getDamage() > 0 || meta.getPersistentDataContainer().getOrDefault(COUNT, PersistentDataType.LONG, 0L) > 0;
    }

    private static long maxOf(ItemStack item, Damageable meta) {
        return ruined(meta) ? 0 : meta.hasMaxDamage() ? meta.getMaxDamage() : item.getType().getMaxDurability();
    }

    /** 수리 결과를 아이템에 반영한다 (파괴·보호권 소모는 호출자가 처리). 성공이면 최대 내구도·횟수 +1, 그 밖에는 횟수 유지. */
    public static void apply(ItemStack item, RepairResolution result) {
        item.editMeta(Damageable.class, meta -> {
            long max = maxOf(item, meta);
            meta.setDamage((int) (max - Math.min(max, result.durability())));
            meta.getPersistentDataContainer().set(COUNT, PersistentDataType.LONG, result.count());
        });
        refreshLore(item);
    }

    /** 툴팁의 내구도·누적 성공·고장 줄을 현재 값으로 맞춘다. 내구도가 없는 아이템은 건드리지 않는다. */
    public static void refreshLore(ItemStack item) {
        item.editMeta(Damageable.class, meta -> {
            if (meta.isUnbreakable()) {
                return;
            }
            long max = maxOf(item, meta);
            if (max <= 0 && !ruined(meta)) {
                return;
            }
            long durability = Math.max(0, max - meta.getDamage());
            long count = Math.max(0, meta.getPersistentDataContainer().getOrDefault(COUNT, PersistentDataType.LONG, 0L));
            var lore = new ArrayList<Component>();
            if (meta.lore() != null) {
                for (var line : meta.lore()) {
                    if (!ours(PlainTextComponentSerializer.plainText().serialize(line))) {
                        lore.add(line);
                    }
                }
            }
            lore.add(line("내구도 " + durability + " / " + max, NamedTextColor.GRAY));
            lore.add(line("누적 수리 성공 " + count + "회", NamedTextColor.GRAY));
            if (durability <= 0) {
                lore.add(line(ruined(meta) ? RUINED_LINE : BROKEN_LINE, NamedTextColor.RED));
            }
            meta.lore(lore);
        });
    }

    static boolean ours(String plain) {
        return DURABILITY_LINE.matcher(plain).matches() || COUNT_LINE.matcher(plain).matches() || plain.equals(BROKEN_LINE)
                || plain.equals(RUINED_LINE);
    }

    private static Component line(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }
}
