package kr.shkworld.shktown.config.workbench;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** workbench.yml click-board: 없으면 기본값, 잘못된 값은 경고하고 기본값 (기능을 끄지 않는다). */
class ClickBoardSettingsTest {
    private static ClickBoardSettings load(String yaml, java.util.List<String> warnings) throws Exception {
        var config = new YamlConfiguration();
        config.loadFromString(yaml);
        return ClickBoardSettings.load(config.getConfigurationSection("click-board"), warnings::add);
    }

    @Test
    void missingSectionUsesDefaults() throws Exception {
        var warnings = new ArrayList<String>();
        assertEquals(ClickBoardSettings.DEFAULT, load("other: 1", warnings));
        assertTrue(warnings.isEmpty());
    }

    @Test
    void readsConfiguredValues() throws Exception {
        var warnings = new ArrayList<String>();
        var settings = load("click-board:\n  input-slots: 18\n  insert-per-click: 1\n  guide-distance: 5.5\n  display-height: 2.0\n  item-height: 0.6\n",
                warnings);
        assertEquals(new ClickBoardSettings(18, 1, 5.5, 2.0, 0.6), settings);
        assertTrue(warnings.isEmpty());
    }

    @Test
    void invalidValuesWarnAndFallBack() throws Exception {
        var warnings = new ArrayList<String>();
        var settings = load("click-board:\n  input-slots: 10\n  insert-per-click: -1\n  guide-distance: 0\n  display-height: 9\n  item-height: -3\n",
                warnings);
        assertEquals(ClickBoardSettings.DEFAULT, settings);
        assertEquals(5, warnings.size());
    }

    @Test
    void constructorRejectsInvalidInputSlots() {
        assertThrows(IllegalArgumentException.class, () -> new ClickBoardSettings(10, 0, 3, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new ClickBoardSettings(9, -1, 3, 1, 0));
    }
}
