package kr.shkworld.shktown.config.reload;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LiveConfigsTest {
    private final Map<String, String> files = new HashMap<>(Map.of("config", "economy: {currency: SHK}\nmelee: {damage: 1}\n"));
    private final List<String> applied = new ArrayList<>();
    private final LiveConfigs configs = new LiveConfigs(this::read, read("config"), () -> applied.add("getConfig"));

    private YamlConfiguration read(String name) {
        var yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(files.get(name));
        } catch (org.bukkit.configuration.InvalidConfigurationException error) {
            throw new IllegalArgumentException(error);
        }
        return yaml;
    }

    /** 한 파일을 쓰는 기능 중 하나라도 새 값을 거절하면 앞의 기능도 이전 값을 유지해야 한다. */
    @Test
    void oneRejectedPartKeepsEveryPartUnchanged() {
        files.put("mining", "price: -1");
        configs.register("mining", yaml -> LiveConfigs.Change.of(() -> applied.add("first")));
        configs.register("mining", yaml -> {
            throw new IllegalArgumentException("price는 0 이상");
        });

        var result = configs.reload("mining");

        assertFalse(result.applied());
        assertEquals("price는 0 이상", result.error());
        assertTrue(applied.isEmpty());
    }

    @Test
    void brokenYamlIsReportedAndNotApplied() {
        files.put("mining", "a: [");
        configs.register("mining", yaml -> LiveConfigs.Change.of(() -> applied.add("mining")));

        assertFalse(configs.reload("mining").applied());
        assertTrue(applied.isEmpty());
    }

    /** 반영되지 않는 키만, 다시 읽을 때마다 켤 때 값과 비교해 알린다. */
    @Test
    void onlyChangedKeysThatNobodyReloadsNeedRestart() {
        configs.registerKeys(yaml -> LiveConfigs.Change.of(() -> applied.add("melee " + yaml.getInt("melee.damage"))), "melee");
        files.put("config", "economy: {currency: GOLD}\nmelee: {damage: 5}\n");

        var first = configs.reload("config");
        var second = configs.reload("config");

        assertEquals(List.of("config.yml economy.currency"), first.restart());
        assertEquals(first.restart(), second.restart());
        assertEquals(List.of("getConfig", "melee 5", "getConfig", "melee 5"), applied);
    }

    /** 서버 파일에 없던 키를 기본값 그대로 적으면 바뀐 것이 없고, 다른 값으로 적으면 재시작이 필요하다. */
    @Test
    void writingTheDefaultValueIsNotAChange() {
        var config = read("config");
        var jar = new YamlConfiguration();
        jar.set("treasury.delay", 60);
        jar.set("treasury.period", 60);
        config.setDefaults(jar);
        var withDefaults = new LiveConfigs(this::read, config, () -> { });
        files.put("config", files.get("config") + "treasury: {delay: 60, period: 30}\n");

        assertEquals(List.of("config.yml treasury.period"), withDefaults.reload("config").restart());
    }

    /** 켤 때부터 잘못된 값은 다른 값의 다시 읽기를 막지 않지만, 새로 잘못 고친 값은 막는다. */
    @Test
    void aValueThatWasAlreadyWrongDoesNotBlockOtherValues() {
        files.put("config", "economy: {currency: SHK}\nmelee: {damage: wrong}\nbank: {max: 1}\n");
        var live = new LiveConfigs(this::read, read("config"), () -> applied.add("getConfig"));
        live.registerKeys(yaml -> {
            if (!yaml.isInt("melee.damage")) {
                throw new IllegalArgumentException("melee.damage");
            }
            return LiveConfigs.Change.of(() -> applied.add("melee"));
        }, "melee");
        live.registerKeys(yaml -> LiveConfigs.Change.of(() -> applied.add("bank " + yaml.getInt("bank.max"))), "bank");

        files.put("config", "economy: {currency: SHK}\nmelee: {damage: wrong}\nbank: {max: 2}\n");
        assertTrue(live.reload("config").applied());
        assertEquals(List.of("getConfig", "bank 2"), applied);

        files.put("config", "economy: {currency: SHK}\nmelee: {damage: worse}\nbank: {max: 3}\n");
        assertFalse(live.reload("config").applied());
        assertEquals(List.of("getConfig", "bank 2"), applied);
    }

    @Test
    void locatedFilesFollowLocations() {
        configs.register("vitals", yaml -> LiveConfigs.Change.of(() -> {}));
        configs.registerLocated("farming", yaml -> LiveConfigs.Change.of(() -> {}));

        assertEquals(List.of("farming"), configs.locatedNames());
        assertEquals(List.of("config", "vitals", "farming"), configs.names());
    }

    @Test
    void locatedConfigKeysMakeConfigFollowLocations() {
        configs.registerLocatedKeys(yaml -> LiveConfigs.Change.of(() -> {}), "cityhall.arrival.waiting-location");

        assertEquals(List.of("config"), configs.locatedNames());
    }

    @Test
    void onlyNewWarningsAreRejected() {
        LiveConfigs.rejectNew("장비", List.of("a", "b"), List.of("b"));

        var error = assertThrows(IllegalArgumentException.class,
                () -> LiveConfigs.rejectNew("장비", List.of("a"), List.of("a", "c")));
        assertEquals("장비: c", error.getMessage());
    }
}
