package kr.shkworld.shktown.config.workbench;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkbenchConfigTest {
    private static WorkbenchConfig load(String text) throws InvalidConfigurationException {
        var yaml = new YamlConfiguration();
        yaml.loadFromString(text);
        return WorkbenchConfig.load(yaml);
    }

    @Test
    void bundledFileLoadsWithoutWarnings() throws IOException, InvalidConfigurationException {
        var yaml = new YamlConfiguration();
        try (var in = Objects.requireNonNull(getClass().getResourceAsStream("/workbench.yml"))) {
            yaml.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        var config = WorkbenchConfig.load(yaml);

        assertEquals(List.of(), config.warnings());
        for (var profession : List.of("woodworking", "smelting", "recycling", "crafting", "cooking")) {
            var layout = config.layout(profession);
            assertEquals("shktown:gui/locked/{recipe}", layout.lockedModel(), profession);
            assertEquals("shktown:gui/empty", layout.blankModel(), profession);
            assertEquals(List.of(46), layout.production().info(), profession);
            assertTrue(layout.production().titleGlyph().contains("workbench_" + profession + "_production"), profession);
        }
        // 재활용은 나올 물건을 한 칸에 하나씩 보인다
        assertEquals(6, config.layout("recycling").production().output().size());
    }

    @Test
    void screenIsTheChestMenuUnlessGlyphworkIsChosen() throws InvalidConfigurationException {
        var config = load("""
                stations:
                  plain: {profession: crafting}
                  chosen: {profession: crafting, screen: glyphwork}
                """);

        assertFalse(config.station("plain").orElseThrow().scene());
        assertTrue(config.station("chosen").orElseThrow().scene());
        assertTrue(config.withRecipes("crafting", Map.of("chosen", Set.of("axe_e"))).station("chosen").orElseThrow().scene());
        assertThrows(IllegalArgumentException.class, () -> load("stations: {bad: {profession: crafting, screen: chest}}"));
    }

    @Test
    void sceneSettingsFallBackWhenTheSectionIsMissing() throws InvalidConfigurationException {
        var yaml = new YamlConfiguration();
        assertEquals(SceneSettings.DEFAULT, SceneSettings.load(yaml));
        yaml.loadFromString("glyphwork: {redraw-ticks: 20, menus: {recycling: shk-workbench-recycling}}");
        var settings = SceneSettings.load(yaml);
        assertEquals(20, settings.redrawTicks());
        assertEquals("shk-workbench-recycling", settings.menu("recycling"));
        assertEquals("shk-workbench", settings.menu("crafting"));
    }

    @Test
    void defaultLayoutHasTenInputSlotsOnSixRows() {
        var layout = WorkbenchLayout.DEFAULT;

        assertEquals(54, layout.size());
        assertEquals(10, layout.production().inputs().size());
    }

    @Test
    void partialSettingsKeepOtherDefaultsAndAcceptSingleSlotOrList() throws InvalidConfigurationException {
        var config = load("""
                gui:
                  layouts:
                    woodworking:
                      production:
                        favorite: 46
                        info: [52]
                        title-glyph: 'x'
                      icons:
                        start: 'shktown:blank'
                        stop: {item: paper, model: 'shktown:gui/stop'}
                      locked-model: 'shktown:locked/{recipe}'
                """);
        var layout = config.layout("woodworking");

        assertEquals(List.of(), config.warnings());
        assertEquals(List.of(46), layout.production().favorite());
        assertEquals(List.of(52), layout.production().info());
        assertEquals("x", layout.production().titleGlyph());
        assertEquals(WorkbenchLayout.DEFAULT.list(), layout.list());
        assertEquals(new WorkbenchLayout.Icon("shktown:blank", ""), layout.icons().get("start"));
        assertEquals(new WorkbenchLayout.Icon("paper", "shktown:gui/stop"), layout.icons().get("stop"));
        assertEquals("shktown:locked/{recipe}", layout.lockedModel());
        assertEquals(WorkbenchLayout.DEFAULT, config.layout("smelting"));
    }

    @Test
    void defaultFilterButtonsExistAndCanBeMovedOrHidden() throws InvalidConfigurationException {
        var defaults = WorkbenchLayout.DEFAULT.list();
        assertEquals(List.of(0, 1, 2), defaults.filterAll());
        assertEquals(List.of(3, 4, 5), defaults.filterFavorites());
        assertEquals(List.of(6, 7, 8), defaults.filterCraftable());

        var config = load("""
                gui:
                  layouts:
                    woodworking:
                      list:
                        filter-all: 50
                        filter-craftable: []
                """);
        var list = config.layout("woodworking").list();

        assertEquals(List.of(), config.warnings());
        assertEquals(List.of(50), list.filterAll());
        assertEquals(List.of(3, 4, 5), list.filterFavorites());
        assertEquals(List.of(), list.filterCraftable());
    }

    @Test
    void filterButtonOnRecipeSlotIsRejected() throws InvalidConfigurationException {
        var config = load("""
                gui:
                  layouts:
                    woodworking:
                      list:
                        filter-all: 9
                """);

        assertEquals(1, config.warnings().size(), config.warnings().toString());
        assertEquals(WorkbenchLayout.DEFAULT, config.layout("woodworking"));
    }

    @Test
    void brokenLayoutFallsBackToDefaultWithoutDroppingStations() throws InvalidConfigurationException {
        var config = load("""
                stations:
                  bench: {profession: woodworking}
                gui:
                  layouts:
                    woodworking:
                      production:
                        output: 18
                    smelting:
                      recipes: [0, 1]
                      inputs: [18]
                      start: 39
                    cooking:
                      list:
                        recipes: []
                """);

        assertTrue(config.station("bench").isPresent());
        assertEquals(3, config.warnings().size(), config.warnings().toString());
        assertEquals(WorkbenchLayout.DEFAULT, config.layout("woodworking"));
        assertEquals(WorkbenchLayout.DEFAULT, config.layout("smelting"));
        assertEquals(WorkbenchLayout.DEFAULT, config.layout("cooking"));
    }
}
