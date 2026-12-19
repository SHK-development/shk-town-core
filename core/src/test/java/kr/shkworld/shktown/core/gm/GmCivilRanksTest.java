package kr.shkworld.shktown.core.gm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Duration;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import kr.shkworld.shktown.core.civil.CivilRules;
import org.junit.jupiter.api.Test;

class GmCivilRanksTest {
    private static CivilRules rules() {
        var agencies = new LinkedHashMap<String, CivilRules.Agency>();
        agencies.put("police", new CivilRules.Agency("police", "경찰청", List.of(
                new CivilRules.Rank("chief", "경찰청장", 0, 0, 0),
                new CivilRules.Rank("sergeant", "경사", 5, 0, 0)), Optional.empty()));
        // 밑줄이 든 기관 ID가 police로 잘못 잘리지 않는지 본다
        agencies.put("police_hq", new CivilRules.Agency("police_hq", "본부", List.of(
                new CivilRules.Rank("head", "본부장", 0, 0, 0)), Optional.empty()));
        return new CivilRules(agencies, Duration.ofMinutes(5), ZoneId.of("Asia/Seoul"));
    }

    @Test
    void ranksFollowConfigOrderAndExtraSlotsAreEmpty() {
        var rules = rules();
        assertEquals("2", GmCivilRanks.value(rules, "police_count"));
        assertEquals("경찰청장", GmCivilRanks.value(rules, "police_1_name"));
        assertEquals("sergeant", GmCivilRanks.value(rules, "police_2_code"));
        assertEquals("", GmCivilRanks.value(rules, "police_3_name"), "직급보다 많은 칸은 빈 값 (메뉴가 숨긴다)");
        assertEquals("1", GmCivilRanks.value(rules, "police_hq_count"));
        assertEquals("head", GmCivilRanks.value(rules, "police_hq_1_code"));
    }

    @Test
    void unknownKeysAreNull() {
        var rules = rules();
        assertNull(GmCivilRanks.value(rules, "fire_count"), "없는 기관");
        assertNull(GmCivilRanks.value(rules, "police_0_name"));
        assertNull(GmCivilRanks.value(rules, "police_x_name"));
        assertNull(GmCivilRanks.value(rules, "police_1_grade"));
        assertNull(GmCivilRanks.value(null, "police_count"), "공무직 설정 없음");
    }
}
