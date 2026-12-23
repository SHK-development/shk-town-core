package kr.shkworld.shktown.core.civil;

import kr.shkworld.shktown.core.civil.PoliceRules.Place;
import kr.shkworld.shktown.core.civil.PoliceRules.Verdict;
import kr.shkworld.shktown.core.location.LocationRegistry;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 경찰 설정 규칙 (CIVIL-REQ-025·027·028·029). */
class PoliceRulesTest {
    private static final String GUN = "shktown:police_pistol";
    private static final PoliceRules.Equipment EQUIPMENT = new PoliceRules.Equipment(Set.of(GUN),
            List.of("police_armory", "police_depot"), true);

    @Test
    void defaultsMatchTheConfirmedPolicy() {
        var rules = PoliceRules.defaults();
        assertEquals(new PoliceRules.Sprint("speed", 1, 3, 30, 2, 500), rules.sprint(), "속도 II·3초·대기 30초");
        assertEquals(3, rules.systemCrime().minOnDuty());
        assertEquals(15, rules.equipment().items().size(), "방탄복과 제복 다섯 부위, 무기와 도구 9종");
        assertEquals("emergency", rules.emergencyArmory().requiredLevel());
    }

    @Test
    void equipmentMayBeCarriedOrKeptInTheArmoryButNotStoredElsewhere() {
        assertEquals(Verdict.ALLOW, EQUIPMENT.check(GUN, Place.CARRY, false));
        assertEquals(Verdict.ALLOW, EQUIPMENT.check(GUN, Place.ARMORY, false));
        assertEquals(Verdict.CANCEL_AND_KICK, EQUIPMENT.check(GUN, Place.STORAGE, false), "개인 창고·엔더 상자·일반 상자");
    }

    @Test
    void otherItemsAreNeverRestricted() {
        assertEquals(Verdict.ALLOW, EQUIPMENT.check("shktown:police_radio", Place.STORAGE, false));
        assertEquals(Verdict.ALLOW, EQUIPMENT.check("", Place.STORAGE, false));
        assertEquals(Verdict.ALLOW, EQUIPMENT.check(null, Place.STORAGE, false));
    }

    @Test
    void anEmptyEquipmentListRestrictsNothing() {
        var none = new PoliceRules.Equipment(Set.of(), List.of("police_armory"), true);
        assertEquals(Verdict.ALLOW, none.check(GUN, Place.STORAGE, false));
    }

    @Test
    void theChiefIsKickedOnlyWhenTheConfigSaysSo() {
        assertEquals(Verdict.CANCEL_AND_KICK, EQUIPMENT.check(GUN, Place.STORAGE, true), "청장도 대상 [임시]");
        var gentle = new PoliceRules.Equipment(Set.of(GUN), List.of(), false);
        assertEquals(Verdict.CANCEL, gentle.check(GUN, Place.STORAGE, true), "청장은 이동만 취소");
        assertEquals(Verdict.CANCEL_AND_KICK, gentle.check(GUN, Place.STORAGE, false), "일반 경찰은 그대로");
        assertEquals(Verdict.ALLOW, gentle.check(GUN, Place.ARMORY, true), "무기고 사이 운반은 허용");
    }

    private static LocationRegistry registry() {
        var worlds = Map.of("city", "world");
        var points = Map.of("police_armory", Map.of("world", "city", "x", 10.5, "y", 64, "z", -3.5));
        var zones = Map.of("police_depot", Map.of("kind", "police", "world", "city", "min", List.of(100, 60, 100),
                "max", List.of(104, 66, 104)));
        return LocationRegistry.parse(worlds, points, zones, "world"::equals);
    }

    @Test
    void anArmoryKeyNamesAPointBlockOrAZone() {
        var registry = registry();
        assertEquals(List.of(), registry.warnings());
        assertTrue(EQUIPMENT.isArmory(registry, "world", 10, 64, -4), "지점이 있는 블록 (10.5, 64, -3.5)");
        assertFalse(EQUIPMENT.isArmory(registry, "world", 11, 64, -4));
        assertFalse(EQUIPMENT.isArmory(registry, "world", 10, 65, -4));
        assertTrue(EQUIPMENT.isArmory(registry, "world", 102, 63, 104), "구역 안, 경계 포함");
        assertFalse(EQUIPMENT.isArmory(registry, "world", 105, 63, 104));
        assertFalse(EQUIPMENT.isArmory(registry, "world_nether", 102, 63, 104), "월드가 다르면 아니다");
    }

    @Test
    void unknownArmoryKeysAreReportedAndNeverMatch() {
        var registry = registry();
        var equipment = new PoliceRules.Equipment(Set.of(GUN), List.of("police_armory", "typo_armory"), true);
        assertEquals(List.of("typo_armory"), equipment.unknownArmories(registry));
        assertEquals(List.of(), EQUIPMENT.unknownArmories(registry));
        assertFalse(new PoliceRules.Equipment(Set.of(GUN), List.of(), true).isArmory(registry, "world", 10, 64, -4));
    }

    @Test
    void settingsAreValidated() {
        assertThrows(IllegalArgumentException.class, () -> new PoliceRules.Equipment(Set.of(), List.of("Bad Key"), true));
        assertThrows(IllegalArgumentException.class, () -> new PoliceRules.Sprint("speed", 1, 3, 30, 1, 500), "한 번 누르기");
        assertThrows(IllegalArgumentException.class, () -> new PoliceRules.Sprint("speed", 1, 0, 30, 2, 500));
        assertThrows(IllegalArgumentException.class, () -> new PoliceRules.Sprint("Speed!", 1, 3, 30, 2, 500));
        assertThrows(IllegalArgumentException.class, () -> new PoliceRules.Sprint("speed", 1, 3, -1, 2, 500));
        assertThrows(IllegalArgumentException.class, () -> new PoliceRules.SystemCrime(-1));
        assertThrows(IllegalArgumentException.class, () -> new PoliceRules.EmergencyArmory("", 1));
        assertThrows(IllegalArgumentException.class, () -> new PoliceRules("Police!", PoliceRules.defaults().sprint(),
                EQUIPMENT, PoliceRules.defaults().emergencyArmory(), PoliceRules.defaults().systemCrime(), true));
    }

    @Test
    void onlyDeputyAndAboveOperateTheEmergencyArmory() {
        var armory = PoliceRules.defaults().emergencyArmory();
        assertTrue(armory.mayOperate(0), "치안총감");
        assertTrue(armory.mayOperate(1), "치안정감");
        assertFalse(armory.mayOperate(2), "치안감부터는 못 한다");
        assertFalse(armory.mayOperate(7));
    }

    @Test
    void systemCrimeNeedsTheMinimumOnDuty() {
        var rules = PoliceRules.defaults();
        assertFalse(rules.canStartSystemCrime(0));
        assertFalse(rules.canStartSystemCrime(2));
        assertTrue(rules.canStartSystemCrime(3), "3명이면 시작할 수 있다");
        assertTrue(rules.canStartSystemCrime(10));
        var stricter = new PoliceRules("police", rules.sprint(), rules.equipment(), rules.emergencyArmory(),
                new PoliceRules.SystemCrime(5), true);
        assertFalse(stricter.canStartSystemCrime(4));
        assertTrue(stricter.canStartSystemCrime(5));
    }

    @Test
    void equipmentIsRemovedOffDutyFromRegularPoliceButAChiefKeepsIt() {
        var duty = new CivilRules.Duty(3, 3, 50_000, 10, false, Duration.ofMinutes(5), true, 3, "police", "경찰 공금",
                Set.of("commissioner"), Set.of("commissioner"), Set.of(), List.of("shktown:police_radio", GUN), false, false,
                Set.of(GUN));
        assertEquals(List.of("shktown:police_radio", GUN), duty.itemsToRemove(false), "일반 경찰은 모두 회수");
        assertEquals(List.of("shktown:police_radio"), duty.itemsToRemove(true), "청장은 장비를 지니고 무전기만 회수");
        assertEquals(Set.of(GUN), duty.headKeptItems());

        var chief = new CivilRules.Rank("commissioner", "치안총감", 0, 185_000, 0);
        var other = new CivilRules.Duty(3, 3, 0, 10, false, Duration.ZERO, true, 3, "medical", "119 공금",
                Set.of(), Set.of(), Set.of(), List.of(), false, false);
        var rules = new CivilRules(Map.of(
                "police", new CivilRules.Agency("police", "경찰청", List.of(chief), java.util.Optional.of(duty)),
                "medical", new CivilRules.Agency("medical", "의료청", List.of(chief), java.util.Optional.of(other))),
                Duration.ofMinutes(5), java.time.ZoneId.of("Asia/Seoul"));
        assertEquals(Set.of(GUN), rules.formerAgencyItems("medical"), "해임·이직하면 청장이 지니던 장비도 회수");
        assertEquals(Set.of(), rules.formerAgencyItems("police"));
    }
}
