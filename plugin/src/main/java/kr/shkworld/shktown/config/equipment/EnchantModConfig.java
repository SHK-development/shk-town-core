package kr.shkworld.shktown.config.equipment;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import kr.shkworld.shktown.core.equipment.BuffRange;
import kr.shkworld.shktown.core.equipment.Enchant;
import kr.shkworld.shktown.core.equipment.EquipCategory;
import kr.shkworld.shktown.core.equipment.EquipMod;
import kr.shkworld.shktown.core.equipment.EquipOption;
import kr.shkworld.shktown.core.equipment.EquipSlot;
import kr.shkworld.shktown.core.equipment.ModRules;
import kr.shkworld.shktown.core.equipment.ModTarget;
import kr.shkworld.shktown.core.equipment.Weighted;
import kr.shkworld.shktown.core.vitals.BuffEffect;
import org.bukkit.configuration.ConfigurationSection;

/**
 * enchant-mod.yml (enchant-mod.md): 인첸트와 개조의 목록, 확률, 비용.
 *
 * @param fees  등급별 마법부여 비용. 첫 번째가 I이다
 * @param books 알 수 없는 서적. 아이템 ID → 내용
 * @param packs 개조서 꾸러미. 아이템 ID → 나오는 개조
 */
public record EnchantModConfig(Items items, int enchantSeconds, List<Fee> fees, ModRules modding, Map<String, Book> books,
                               Map<String, Weighted<EquipMod>> packs, Map<String, Enchant> enchants, Map<String, EquipMod> mods) {
    private static final String FILE = "enchant-mod.yml ";

    /** 설정을 읽지 못했을 때. 장비는 그대로 쓰고 인첸트와 개조만 할 수 없다. */
    public static final EnchantModConfig NONE = new EnchantModConfig(new Items("", "", "", "", ""), 0, List.of(),
            new ModRules(0, 1, 0, 0, 0, 0), Map.of(), Map.of(), Map.of(), Map.of());

    /** 개봉한 서적과 개조서, 촉진제, 보호권의 아이템 ID. */
    public record Items(String book, String scroll, String booster, String repairProtection, String durabilityProtection) {}

    /** @param treasury 비용 가운데 국고로 가는 금액. 나머지는 사라진다 */
    public record Fee(long amount, long treasury) {
        public Fee {
            if (amount < 1 || treasury < 0 || treasury > amount) {
                throw new IllegalArgumentException("비용은 1 이상, 국고 귀속액은 0 이상 비용 이하여야 합니다: " + amount + ", " + treasury);
            }
        }
    }

    /** 알 수 없는 서적을 열 때의 분류와 종류 확률표. */
    public record Book(Weighted<EquipCategory> categories, Weighted<Enchant> enchants) {}

    public EnchantModConfig {
        fees = List.copyOf(fees);
        books = Map.copyOf(books);
        packs = Map.copyOf(packs);
        enchants = Map.copyOf(enchants);
        mods = Map.copyOf(mods);
    }

    public static EnchantModConfig load(ConfigurationSection config) {
        var enchants = new LinkedHashMap<String, Enchant>();
        each(config, "enchants", (id, section) -> enchants.put(id, enchant(id, section)));
        var clothing = new LinkedHashSet<EquipSlot>();
        for (var name : config.getStringList("clothing-slots")) {
            clothing.add(EquipSlot.byId(name).orElseThrow(
                    () -> new IllegalArgumentException(FILE + "clothing-slots: 알 수 없는 부위입니다: " + name)));
        }
        var mods = new LinkedHashMap<String, EquipMod>();
        var packed = new LinkedHashMap<String, Map<EquipMod, Double>>();
        each(config, "mods", (id, section) -> {
            var mod = new EquipMod(id, text(section, "name"), section.getString("grade", ""),
                    ModTarget.list(section.getStringList("targets"), clothing), ranges(section));
            mods.put(id, mod);
            packed.computeIfAbsent(text(section, "pack"), key -> new LinkedHashMap<>()).put(mod, section.getDouble("chance", 0));
        });
        var packs = new LinkedHashMap<String, Weighted<EquipMod>>();
        var names = section(config, "packs");
        packed.forEach((pack, chances) -> at("packs." + pack, () -> packs.put(text(names, pack), evenly(chances))));
        var books = new LinkedHashMap<String, Book>();
        each(config, "books", (number, section) -> books.put(text(section, "item"), book(section, enchants)));

        var enchanting = section(config, "enchanting");
        var fees = new ArrayList<Fee>();
        var amounts = enchanting.getLongList("fees");
        var treasury = enchanting.getLongList("treasury");
        at("enchanting", () -> {
            if (amounts.size() != treasury.size()) {
                throw new IllegalArgumentException("fees와 treasury의 개수가 다릅니다.");
            }
            for (int i = 0; i < amounts.size(); i++) {
                fees.add(new Fee(amounts.get(i), treasury.get(i)));
            }
            int grades = enchants.values().stream().mapToInt(Enchant::maxGrade).max().orElse(0);
            if (fees.size() < grades) {
                throw new IllegalArgumentException("비용이 없는 등급이 있습니다: " + fees.size() + "/" + grades);
            }
        });
        var items = section(config, "items");
        var modding = section(config, "modding");
        return at("modding", () -> new EnchantModConfig(new Items(text(items, "book"), text(items, "scroll"), text(items, "booster"),
                text(items, "repair-protection"), text(items, "durability-protection")),
                Math.max(0, enchanting.getInt("seconds")), fees,
                new ModRules(modding.getInt("seconds"), modding.getInt("tries"), modding.getDouble("success-rate", -1),
                        modding.getDouble("booster-rate", -1), modding.getInt("booster-max"), modding.getDouble("wear-rate", -1)),
                books, packs, enchants, mods));
    }

    /** 이 등급의 마법부여 비용. */
    public Fee fee(int grade) {
        return fees.get(grade - 1);
    }

    /** 장비에 남은 인첸트의 이름(체력 III). 목록에서 지운 것은 비어 있다. */
    public Optional<String> enchantName(EquipOption option) {
        int at = option.id().lastIndexOf(':');
        if (at < 0) {
            return Optional.empty();
        }
        var enchant = enchants.get(option.id().substring(0, at));
        try {
            int grade = Integer.parseInt(option.id().substring(at + 1));
            return enchant == null || grade < 1 || grade > enchant.maxGrade() ? Optional.empty() : Optional.of(enchant.title(grade));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    /** 장비에 남은 개조의 수식어(뾰족한). 목록에서 지운 것은 비어 있다. */
    public Optional<String> modName(EquipOption option) {
        return Optional.ofNullable(mods.get(option.id())).map(EquipMod::name);
    }

    private static Enchant enchant(String id, ConfigurationSection section) {
        var grades = new ArrayList<Weighted<Double>>();
        var chance = new LinkedHashMap<Integer, Double>();
        for (var grade : section.getMapList("grades")) {
            var values = new LinkedHashMap<Double, Double>();
            if (!(grade.get("values") instanceof List<?> rows) || !(grade.get("chance") instanceof Number odds)) {
                throw new IllegalArgumentException("grades에는 chance와 values가 있어야 합니다.");
            }
            for (var row : rows) {
                var pair = String.valueOf(row).split("=", -1);
                if (pair.length != 2) {
                    throw new IllegalArgumentException("'수치=확률' 형식이어야 합니다: " + row);
                }
                if (values.put(Double.valueOf(pair[0].strip()), Double.valueOf(pair[1].strip())) != null) {
                    throw new IllegalArgumentException("같은 수치가 두 번 있습니다: " + row);
                }
            }
            grades.add(new Weighted<>(values));
            chance.put(grades.size(), odds.doubleValue());
        }
        return new Enchant(id, text(section, "name"), effect(text(section, "effect")), grades, new Weighted<>(chance));
    }

    private static Book book(ConfigurationSection section, Map<String, Enchant> enchants) {
        var categories = new LinkedHashMap<EquipCategory, Double>();
        var kinds = section(section, "categories");
        for (var name : kinds.getKeys(false)) {
            categories.put(EquipCategory.valueOf(name.toUpperCase(Locale.ROOT)), kinds.getDouble(name));
        }
        var chances = new LinkedHashMap<Enchant, Double>();
        var list = section(section, "enchants");
        for (var id : list.getKeys(false)) {
            var enchant = enchants.get(id);
            if (enchant == null) {
                throw new IllegalArgumentException("목록에 없는 인첸트입니다: " + id);
            }
            chances.put(enchant, list.getDouble(id));
        }
        return new Book(new Weighted<>(categories), new Weighted<>(chances));
    }

    /** 확률을 적지 않은(0) 개조가 남은 확률을 똑같이 나눠 가진다. */
    private static Weighted<EquipMod> evenly(Map<EquipMod, Double> chances) {
        double left = 100 - chances.values().stream().mapToDouble(Double::doubleValue).sum();
        long open = chances.values().stream().filter(chance -> chance == 0).count();
        var all = new LinkedHashMap<EquipMod, Double>();
        chances.forEach((mod, chance) -> all.put(mod, chance == 0 ? left / open : chance));
        return new Weighted<>(all);
    }

    private static Map<BuffEffect, BuffRange> ranges(ConfigurationSection section) {
        var buffs = new EnumMap<BuffEffect, BuffRange>(BuffEffect.class);
        var list = section(section, "buffs");
        for (var key : list.getKeys(false)) {
            buffs.put(effect(key), BuffRange.parse(list.getString(key, "")));
        }
        return buffs;
    }

    private static BuffEffect effect(String name) {
        try {
            return BuffEffect.valueOf(name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException("알 수 없는 효과입니다: " + name);
        }
    }

    private static String text(ConfigurationSection section, String key) {
        var text = section.getString(key, "");
        if (text.isBlank()) {
            throw new IllegalArgumentException(key + ": 값이 없습니다.");
        }
        return text;
    }

    private static ConfigurationSection section(ConfigurationSection config, String key) {
        var section = config.getConfigurationSection(key);
        if (section == null) {
            throw new IllegalArgumentException(FILE + key + ": 항목이 없습니다.");
        }
        return section;
    }

    private interface Entry {
        void read(String id, ConfigurationSection section);
    }

    private static void each(ConfigurationSection config, String path, Entry entry) {
        var list = section(config, path);
        for (var id : list.getKeys(false)) {
            at(path + "." + id, () -> entry.read(id, section(list, id)));
        }
    }

    private static void at(String path, Runnable read) {
        at(path, () -> {
            read.run();
            return null;
        });
    }

    /** 잘못된 곳을 찾을 수 있게 위치를 붙인다. */
    private static <T> T at(String path, java.util.function.Supplier<T> read) {
        try {
            return read.get();
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException(FILE + path + ": " + error.getMessage(), error);
        }
    }
}
