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
            assertFalse(storage.reserveDay(connection, id, LicenseType.WOODCUTTING, "e", 20_000));
            assertTrue(storage.reserveDay(connection, id, LicenseType.WOODCUTTING, "c", 20_000));
            assertTrue(storage.reserveDay(connection, id, LicenseType.WOODCUTTING, "e", 20_001));
            storage.releaseDay(connection, id, LicenseType.WOODCUTTING, "e", 20_001);
            assertTrue(storage.reserveDay(connection, id, LicenseType.WOODCUTTING, "e", 20_001));
            assertTrue(licenses.promote(connection, id, LicenseType.WOODCUTTING, 7, 120));
            assertEquals(new LifeLicenseRepository.Progress(6, 0), storage.progress(connection, id,
                    LicenseType.WOODCUTTING, new GatheringStorage.Legacy(7, 120, Map.of())).orElseThrow());
        }
    }

    @Test
    void experienceIsFixedPerHarvestAndDoesNotGrowWithExtraYield() throws Exception {
        for (var job : new GatheringRules[]{rules("mining", LicenseType.MINING), rules("woodcutting", LicenseType.WOODCUTTING)}) {
            var tool = new GatheringRules.Tool(0, 2);
            assertEquals(2, job.quantity(1, tool), "extraPercent 미만 roll은 자원 2개");
            assertEquals(1, job.quantity(2, tool), "extraPercent 이상 roll은 자원 1개");
            assertEquals(1, job.quantity(0, new GatheringRules.Tool(0, 0)), "extraPercent 0은 추가 획득 없음");
            assertEquals(job.xp(), job.experience());
            assertEquals(2, job.experience(), "채집 1회 2 XP (POLICIES-POL-032)");
        }
    }

    /** MINING-REQ-002: 0.4%·0.3% 같은 소수 확률을 표현한다. 기존 정수 퍼센트 설정은 같은 의미로 읽는다. */
    @Test
    void extraItemChanceIsReadInBasisPointsSoFractionalPercentsWork() throws Exception {
        var mining = rules("mining", LicenseType.MINING).extras();
        assertEquals(2500, mining.get("shktown:mining_sulfur"), "25%");
        assertEquals(100, mining.get("shktown:mining_amethyst"), "1%");
        assertEquals(40, mining.get("shktown:mining_garnet"), "0.4%: 정수로 읽으면 0이 되어 조용히 안 나온다");
        assertEquals(30, mining.get("shktown:mining_topaz"));
        assertEquals(30, mining.get("shktown:mining_opal"));
        assertEquals(1000, rules("woodcutting", LicenseType.WOODCUTTING).extras().get("shktown:logging_apple"),
                "기존 정수 10은 그대로 10%");

        assertTrue(GatheringRules.extraDrops(40, 39));
        assertFalse(GatheringRules.extraDrops(40, 40));
        assertFalse(GatheringRules.extraDrops(0, 0));
        assertTrue(GatheringRules.extraDrops(GatheringRules.EXTRA_SCALE, GatheringRules.EXTRA_SCALE - 1), "100%");

        assertEquals(1, GatheringRules.basisPoints("x", 0.01));
        for (double invalid : new double[]{0.005, -1, 100.01, Double.NaN}) {
            assertThrows(IllegalArgumentException.class, () -> GatheringRules.basisPoints("x", invalid), "" + invalid);
        }
    }

    @Test
    void experienceKeyIsRenamedButLegacyKeyStillWorks() {
        var current = new YamlConfiguration();
        current.set("harvest.xp-per-action", 3);
        assertEquals(3, GatheringRules.experiencePerAction(current));

        var legacy = new YamlConfiguration();
        legacy.set("harvest.xp-per-item", 4);
        assertEquals(4, GatheringRules.experiencePerAction(legacy), "이전 키로 저장된 서버 설정 값이 유실되지 않는다");

        var both = new YamlConfiguration();
        both.set("harvest.xp-per-action", 5);
        both.set("harvest.xp-per-item", 9);
        assertEquals(5, GatheringRules.experiencePerAction(both), "새 키가 우선한다");

        assertEquals(0, GatheringRules.experiencePerAction(new YamlConfiguration()), "둘 다 없으면 0이고 load가 거부한다");
    }

    private GatheringRules rules(String name, LicenseType type) throws Exception {
        try (var resource = Objects.requireNonNull(getClass().getResourceAsStream("/" + name + ".yml"));
             var reader = new InputStreamReader(resource, StandardCharsets.UTF_8)) {
            return GatheringRules.load(type, YamlConfiguration.loadConfiguration(reader));
        }
    }
}
