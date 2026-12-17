package kr.shkworld.shktown.core.repair;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AgencyEquipmentTest {
    private final AgencyEquipment equipment = new AgencyEquipment(Map.of(
            "police", List.of("shktown:police_*", "shktown:civil_police_uniform"),
            "medical", List.of("shktown:medical_*")));

    @Test
    void classifiesByCraftEngineIdPrefixAndExactId() {
        assertEquals("police", equipment.agencyOf("shktown:police_baton", null).orElseThrow());
        assertEquals("police", equipment.agencyOf("shktown:civil_police_uniform", null).orElseThrow());
        assertEquals("medical", equipment.agencyOf("shktown:medical_uniform_male_head", null).orElseThrow());
    }

    @Test
    void ordinaryAndUnknownItemsAreNotAgencyEquipment() {
        assertTrue(equipment.agencyOf("shktown:iron_pickaxe", null).isEmpty());
        assertTrue(equipment.agencyOf(null, null).isEmpty(), "바닐라 아이템");
        assertTrue(equipment.agencyOf("shktown:civil_police_uniform_x", null).isEmpty(), "정확 일치 패턴은 접두로 번지지 않는다");
    }

    @Test
    void markerWinsOverId() {
        assertEquals("cityhall", equipment.agencyOf("shktown:iron_pickaxe", "cityhall").orElseThrow());
        assertEquals("cityhall", equipment.agencyOf("shktown:police_baton", "cityhall").orElseThrow());
        assertTrue(equipment.agencyOf("shktown:iron_pickaxe", " ").isEmpty());
    }
}
