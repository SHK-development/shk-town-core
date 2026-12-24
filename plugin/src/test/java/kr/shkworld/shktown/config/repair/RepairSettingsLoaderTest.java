package kr.shkworld.shktown.config.repair;

import kr.shkworld.shktown.core.repair.RepairOutcome;
import kr.shkworld.shktown.core.repair.RepairTier;
import kr.shkworld.shktown.core.vitals.Work;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;

/** 기본 repair.yml이 기획서(repair.md) 확정 표·임시값과 같은지, 잘못된 설정은 거부하는지. */
class RepairSettingsLoaderTest {
    private YamlConfiguration bundled() throws Exception {
        try (var reader = new InputStreamReader(Objects.requireNonNull(getClass().getResourceAsStream("/repair.yml")),
                StandardCharsets.UTF_8)) {
            return YamlConfiguration.loadConfiguration(reader);
        }
    }

    @Test
    void bundledSettingsMatchThePlan() throws Exception {
        var settings = RepairSettingsLoader.load(bundled());

        var station = settings.facilities().get("station").profile();
        assertEquals(1000, station.fees().get(RepairTier.GREEN));
        assertEquals(2500, station.fees().get(RepairTier.YELLOW));
        assertEquals(5000, station.fees().get(RepairTier.RED));
        assertEquals(5000, station.fees().get(RepairTier.BLACK));
        assertEquals(50, station.successPercent());
        assertEquals(1, station.destroyMultiplier());

        var merchant = settings.facilities().get("merchant").profile();
        assertEquals(2000, merchant.fees().get(RepairTier.GREEN));
        assertEquals(10000, merchant.fees().get(RepairTier.BLACK));
        assertEquals(2, merchant.destroyMultiplier());

        // 기획서 표: 스테이션 N=0 파괴 1%, 상인 N=0 파괴 2%
        assertEquals(1, station.destroyPercent(0));
        assertEquals(2, merchant.destroyPercent(0));
        assertEquals(RepairOutcome.SUCCESS, station.quote(50, 100, 0, false).resolve(0));
    }

    @Test
    void toolsWearByOneWhenTheSiteFileHasNoWearSection() throws Exception {
        var yaml = bundled();
        yaml.set("work-wear", null);
        for (var work : Work.values()) {
            assertEquals(1, RepairSettingsLoader.load(yaml).workWear().get(work), work.key());
        }
        yaml.set("work-wear.mining", 3);
        assertEquals(3, RepairSettingsLoader.load(yaml).workWear().get(Work.MINING));
        yaml.set("work-wear.mining", -1);
        assertThrows(IllegalArgumentException.class, () -> RepairSettingsLoader.load(yaml));
    }

    @Test
    void agencyFacilitiesAreProvisionalAndChargeTheirBudget() throws Exception {
        var settings = RepairSettingsLoader.load(bundled());

        for (var id : new String[] {"police", "medical", "cityhall", "broadcast"}) {
            var facility = settings.facilities().get(id);
            assertNotNull(facility, id);
            assertTrue(facility.agency());
            assertEquals(id, facility.account());
        }
        assertFalse(settings.facilities().get("station").agency());
        assertEquals(settings.facilities().get("station").profile().fees(),
                settings.facilities().get("police").profile().fees(), "R-1: 스테이션 요금과 같다");
    }

    @Test
    void protectionIsOnAtGeneralFacilitiesOnlyAndStatBonusIsOff() throws Exception {
        var settings = RepairSettingsLoader.load(bundled());

        assertTrue(settings.enabled());
        assertTrue(settings.protectionEnabled());
        assertFalse(settings.statBonusRequested());
        assertEquals("shktown:repair_protection", settings.protectionItem());
        assertTrue(settings.facilities().get("station").profile().protectionAllowed());
        assertTrue(settings.facilities().get("merchant").profile().protectionAllowed());
        assertFalse(settings.facilities().get("police").profile().protectionAllowed(), "R-3: 기관은 보호권 미적용");
    }

    @Test
    void agencyEquipmentIsRecognisedByCraftEngineId() throws Exception {
        var equipment = RepairSettingsLoader.load(bundled()).equipment();

        assertEquals("police", equipment.agencyOf("shktown:police_baton", null).orElseThrow());
        assertEquals("medical", equipment.agencyOf("shktown:medical_first_aid_kit", null).orElseThrow());
        assertTrue(equipment.agencyOf("shktown:logging_axe", null).isEmpty());
    }

    @Test
    void protectionCanBeTurnedOff() throws Exception {
        var yaml = bundled();
        yaml.set("protection.enabled", false);

        var settings = RepairSettingsLoader.load(yaml);

        assertFalse(settings.facilities().get("merchant").profile().protectionAllowed());
    }

    @Test
    void rejectsBrokenSettings() throws Exception {
        var decimal = bundled();
        decimal.set("success-percent", 50.5);
        assertThrows(IllegalArgumentException.class, () -> RepairSettingsLoader.load(decimal));

        var inverted = bundled();
        inverted.set("tiers.yellow-min", 80);
        assertThrows(IllegalArgumentException.class, () -> RepairSettingsLoader.load(inverted));

        var missingFee = bundled();
        missingFee.set("facilities.station.fees.red", null);
        assertThrows(IllegalArgumentException.class, () -> RepairSettingsLoader.load(missingFee));

        var badAccount = bundled();
        badAccount.set("provisional.agency.institutions.police.account", "Bad Account!");
        assertThrows(IllegalArgumentException.class, () -> RepairSettingsLoader.load(badAccount));

        var duplicate = bundled();
        duplicate.set("provisional.agency.institutions.station.account", "police");
        assertThrows(IllegalArgumentException.class, () -> RepairSettingsLoader.load(duplicate));
    }
}
