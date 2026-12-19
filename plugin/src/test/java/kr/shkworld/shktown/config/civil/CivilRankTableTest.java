package kr.shkworld.shktown.config.civil;

import kr.shkworld.shktown.core.civil.CivilRules;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 기본 civil-service.yml이 직급표(design/공무직 직급표, CIVIL-REQ-002. 시청 직급명은 [직업] 시청 기획서 본문)와 기관별
 * 인사·근무 권한(CIVIL-REQ-008, 경찰·의료 기획서) 구성을 그대로 담고 있는지 고정한다. 값을 바꾸는 것은 운영 설정이지만, 배포 기본값이 직급표에서 벗어나면 이 테스트가 알린다.
 */
class CivilRankTableTest {
    private static CivilRules shipped() throws Exception {
        try (var in = Objects.requireNonNull(CivilRankTableTest.class.getClassLoader()
                .getResourceAsStream("civil-service.yml"))) {
            return CivilConfig.parse(YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8)));
        }
    }

    private static List<String> table(CivilRules rules, String agency) {
        return rules.agency(agency).orElseThrow().ranks().stream()
                .map(r -> r.grade() + ":" + r.code() + ":" + r.name()).toList();
    }

    @Test
    void fiveAgenciesWithoutEducation() throws Exception {
        assertEquals(List.of("cityhall", "culture", "medical", "police", "prosecution"),
                shipped().agencies().keySet().stream().sorted().toList(), "교육청은 직급표에 없다");
    }

    @Test
    void cityHallRankTable() throws Exception {
        assertEquals(List.of("0:mayor:시청장", "1:manager:시청관리관", "2:director:시청이사관", "3:officer:시청사무관",
                "4:chief_clerk:시청주사", "5:assistant:시청주사보", "6:clerk:시청서기", "7:junior:시청서기보"),
                table(shipped(), "cityhall"));
    }

    @Test
    void policeRankTable() throws Exception {
        assertEquals(List.of("0:commissioner:치안총감", "1:deputy:치안정감", "2:superintendent_general:치안감",
                "3:senior_superintendent:경무관", "4:superintendent:총경", "5:chief_inspector:경정", "6:inspector:경감",
                "6:lieutenant:경위", "7:sergeant:경사", "7:officer:순경"), table(shipped(), "police"));
    }

    @Test
    void medicalRankTable() throws Exception {
        assertEquals(List.of("0:chief:의료청장", "1:senior:수석교수", "2:professor:교수", "3:fellow:전임의",
                "4:specialist:전문의", "5:resident:전공의", "6:intern:수련의", "7:general:일반의"), table(shipped(), "medical"));
    }

    @Test
    void cultureAndProsecutionOnlyHoldNamesAndPermissions() throws Exception {
        var rules = shipped();
        assertEquals(List.of("0:chief:문화청장", "1:vice:차장", "3:office:실장", "4:bureau:국장", "6:team:팀장"), table(rules, "culture"));
        assertEquals(List.of("0:chief:공소청장", "1:vice:차장검사", "3:senior:부장검사", "5:regular:평검사", "6:junior:검사시보"),
                table(rules, "prosecution"));
        assertTrue(rules.agency("culture").orElseThrow().duty().isEmpty(), "근무 체계가 없는 기관(POL-090)");
        assertTrue(rules.agency("prosecution").orElseThrow().duty().isEmpty());
    }

    /** 기관별 근무 권한: 강제 퇴근·추가근무 승인·AFK 알림 대상 직급 (시청장·치안총감/정감·의료청장/수석교수). */
    @Test
    void dutyRolesPerAgency() throws Exception {
        var rules = shipped();
        var cityhall = rules.agency("cityhall").orElseThrow().duty().orElseThrow();
        assertEquals(Set.of("mayor"), cityhall.managers());
        assertEquals(Set.of("mayor"), cityhall.approvers());
        assertEquals(false, cityhall.overtimeApproval(), "시청 추가근무는 승인 없이 [확정]");
        var police = rules.agency("police").orElseThrow().duty().orElseThrow();
        assertEquals(Set.of("commissioner", "deputy"), police.managers());
        assertEquals(Set.of("commissioner"), police.approvers());
        assertEquals(true, police.overtimeApproval(), "경찰 추가근무는 승인이 필요하다");
        var medical = rules.agency("medical").orElseThrow().duty().orElseThrow();
        assertEquals(Set.of("chief", "senior"), medical.managers());
        assertEquals(Set.of("chief", "senior"), medical.approvers());
        assertEquals(true, medical.overtimeApproval(), "의료 추가근무는 승인이 필요하다");
    }

    /** 경찰 경정 이상·청장은 추가근무 승인이 필요 없다 (경찰 기획서 주석, T-CORE-045). 의료청은 청장만. */
    @Test
    void policeFromChiefInspectorUpNeedNoOvertimeApproval() throws Exception {
        var rules = shipped();
        var police = rules.agency("police").orElseThrow();
        var duty = police.duty().orElseThrow();
        for (var code : List.of("commissioner", "deputy", "superintendent_general", "senior_superintendent", "superintendent",
                "chief_inspector")) {
            assertFalse(duty.needsApproval(police.rank(code).orElseThrow()), code);
        }
        for (var code : List.of("inspector", "lieutenant", "sergeant", "officer")) {
            assertTrue(duty.needsApproval(police.rank(code).orElseThrow()), code + "(경감 이하)");
        }
        var medical = rules.agency("medical").orElseThrow();
        assertFalse(medical.duty().orElseThrow().needsApproval(medical.head()));
        assertTrue(medical.duty().orElseThrow().needsApproval(medical.rank("senior").orElseThrow()), "수석교수도 승인 대상");
        var cityhall = rules.agency("cityhall").orElseThrow();
        assertFalse(cityhall.duty().orElseThrow().needsApproval(cityhall.rank("manager").orElseThrow()), "시청은 승인 없음");
    }
}
