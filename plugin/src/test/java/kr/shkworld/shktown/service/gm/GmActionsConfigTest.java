package kr.shkworld.shktown.service.gm;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Objects;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 기본 config.yml의 gm.actions가 모두 유효하고, 대표 사유 그룹이 admin-audit.reasons에 있다. */
class GmActionsConfigTest {
    @Test
    void defaultActionsAllLoadWithKnownReasonGroups() throws Exception {
        YamlConfiguration config;
        try (var in = Objects.requireNonNull(getClass().getClassLoader().getResourceAsStream("config.yml"))) {
            config = YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        var warnings = new ArrayList<String>();
        var logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override public void publish(LogRecord record) { warnings.add(record.getMessage()); }
            @Override public void flush() { }
            @Override public void close() { }
        });

        var specs = GmActions.load(config.getConfigurationSection("gm.actions"), logger::warning);

        assertEquals(java.util.List.of(), warnings);
        assertEquals(config.getConfigurationSection("gm.actions").getKeys(false), specs.keySet());
        for (var spec : specs.values()) {
            if (spec.audit() != kr.shkworld.shktown.core.gm.GmActionSpec.Audit.NONE) { // 보기만 하는 동작은 사유를 받지 않는다
                assertTrue(config.isList("admin-audit.reasons." + spec.reasons()), spec.id() + ": " + spec.reasons());
            }
        }
    }
}
