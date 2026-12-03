package kr.shkworld.shktown.gathering;

import kr.shkworld.shktown.license.LicenseType;
import kr.shkworld.shktown.license.life.LifeLicenseRepository;
import kr.shkworld.shktown.license.life.LifeLicenseSchema;
import org.bukkit.configuration.file.YamlConfiguration;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class GatheringTest {
    @Test
    void bothRulesLoadAndSelectCraftEngineDrops() throws Exception {
        var mining = rules("mining", LicenseType.MINING);
        var wood = rules("woodcutting", LicenseType.WOODCUTTING);
        for (var job : new GatheringRules[]{mining, wood}) {
            assertEquals(400, job.ticks());
            assertEquals(1_200_000, job.respawnMillis());
            assertEquals(10, job.min());
            assertEquals(15, job.max());
        }
        assertEquals("shktown:mining_coal", mining.drop(8, 94));
        assertEquals("shktown:mining_copper_ore", mining.drop(8, 95));
        assertEquals("shktown:mining_iron_ore", mining.drop(6, 95));
        assertEquals("shktown:log_e", wood.drop(6, 79));
        assertEquals("shktown:log_d", wood.drop(6, 80));
        assertEquals("shktown:log_c", wood.drop(6, 95));
        assertEquals(350, wood.duration(5, wood.tools().get("shktown:logging_axe_d")));
    }

    @Test
    void legacyProgressIsImportedOnlyOnceAndDailyDeliveryIsIndependentByTier() throws Exception {
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL");
        var licenses = new LifeLicenseRepository();
        var storage = new GatheringStorage(null, licenses);
        var id = UUID.randomUUID();
        try (var connection = db.getConnection()) {
            LifeLicenseSchema.initialize(db);
            storage.initialize(db);
            assertEquals(new LifeLicenseRepository.Progress(7, 120), storage.progress(connection, id,
                    LicenseType.WOODCUTTING, new GatheringStorage.Legacy(7, 120, Map.of("e", 20_000L))).orElseThrow());
            assertFalse(storage.reserveDay(connection, id, "e", 20_000));
            assertTrue(storage.reserveDay(connection, id, "c", 20_000));
            assertTrue(storage.reserveDay(connection, id, "e", 20_001));
            storage.releaseDay(connection, id, "e", 20_001);
            assertTrue(storage.reserveDay(connection, id, "e", 20_001));
            assertTrue(storage.promote(connection, id, 7, 120));
            assertEquals(new LifeLicenseRepository.Progress(6, 0), storage.progress(connection, id,
                    LicenseType.WOODCUTTING, new GatheringStorage.Legacy(7, 120, Map.of())).orElseThrow());
        }
    }

    private GatheringRules rules(String name, LicenseType type) throws Exception {
        try (var resource = Objects.requireNonNull(getClass().getResourceAsStream("/" + name + ".yml"));
             var reader = new InputStreamReader(resource, StandardCharsets.UTF_8)) {
            return GatheringRules.load(type, YamlConfiguration.loadConfiguration(reader));
        }
    }
}
