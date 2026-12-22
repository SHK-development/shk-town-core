package kr.shkworld.shktown.core.civil;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 공무직 급여 규칙 (civil-service.md CIVIL-REQ-009·010·013, 의료청 기획서 표). */
class CivilRulesTest {
    private static final CivilRules.Duty DUTY = new CivilRules.Duty(3, 3, 50_000, 10, false, Duration.ofMinutes(5), true, 3,
            "medical", "119 공금", Set.of("chief", "senior"), Set.of("chief", "senior"), Set.of(), List.of(), false, false);
    private static final CivilRules.Rank CHIEF = new CivilRules.Rank("chief", "의료청장", 0, 155_000, 0);
    private static final CivilRules.Rank GP = new CivilRules.Rank("gp", "일반의", 7, 120_000, 0);

    @Test
    void pendingOvertimeIsWorkPastBasicHoursUpToTheOvertimeLimitUntilApproved() {
        assertEquals(0, DUTY.pendingOvertimeSeconds(3 * 3600, false), "기본 시간까지는 대기 없음");
        assertEquals(90 * 60, DUTY.pendingOvertimeSeconds(4 * 3600 + 30 * 60, false));
        assertEquals(3 * 3600, DUTY.pendingOvertimeSeconds(9 * 3600, false), "추가근무 한도까지만");
        assertEquals(0, DUTY.pendingOvertimeSeconds(5 * 3600, true), "승인되면 대기 없음");
    }

    @Test
    void paidNetSumsBasicAndOvertimeHoursAfterTax() {
        assertEquals(0, DUTY.paidNet(0, GP));
        // 기본 3시간 120,000 - 세금 12,000 = 108,000씩, 추가 1시간 50,000 - 5,000 = 45,000
        assertEquals(3 * 108_000 + 45_000, DUTY.paidNet(4, GP));
        assertEquals(3 * 108_000 + 3 * 45_000, DUTY.paidNet(99, GP), "유급 한도를 넘는 값은 한도까지만");
    }

    @Test
    void payableHoursFollowsBasicAndApprovedOvertime() {
        assertEquals(0, DUTY.payableHours(3599, false), "60분 전에는 지급 없음");
        assertEquals(1, DUTY.payableHours(3600, false));
        assertEquals(3, DUTY.payableHours(5 * 3600, false), "승인 없으면 기본 3시간까지");
        assertEquals(5, DUTY.payableHours(5 * 3600 + 10, true));
        assertEquals(6, DUTY.payableHours(7 * 3600, true), "하루 최대 유급 6시간");
    }

    @Test
    void grossAndTaxMatchThePlanTable() {
        // 의료청장 하루 최대 615,000 = 155,000×3 + 50,000×3
        long total = 0;
        for (int hour = 1; hour <= 6; hour++) {
            total += DUTY.gross(hour, CHIEF);
        }
        assertEquals(615_000, total);
        assertEquals(120_000, DUTY.gross(3, GP));
        assertEquals(50_000, DUTY.gross(4, GP), "추가근무는 직급 시급 대신 50,000");
        assertEquals(new CivilRules.Pay(120_000, 12_000, 108_000), DUTY.pay(120_000));
        assertEquals(new CivilRules.Pay(155_555, 15_555, 140_000), DUTY.pay(155_555), "세금은 원 단위 내림");
        assertThrows(IllegalArgumentException.class, () -> DUTY.gross(7, GP));
    }

    @Test
    void agencyValidation() {
        assertThrows(IllegalArgumentException.class, () -> new CivilRules.Agency("medical", "의료청", List.of(GP), Optional.of(DUTY)),
                "기관장급이 없으면 거부");
        assertThrows(IllegalArgumentException.class, () -> new CivilRules.Agency("medical", "의료청",
                List.of(CHIEF, GP, new CivilRules.Rank("gp", "x", 6, 1, 0)), Optional.empty()), "직급 코드 중복 거부");
        assertThrows(IllegalArgumentException.class, () -> new CivilRules.Agency("medical", "의료청", List.of(CHIEF, GP),
                Optional.of(new CivilRules.Duty(3, 3, 50_000, 10, false, Duration.ZERO, true, 3, "medical", "공금",
                        Set.of("nobody"), Set.of(), Set.of(), List.of(), false, false))), "규칙에 없는 직급 거부");
        var culture = new CivilRules.Agency("culture", "문화청", List.of(new CivilRules.Rank("chief", "문화청장", 0, 0, 0)),
                Optional.empty());
        assertEquals(1, culture.head().quota(), "기관장급 정원은 언제나 1");
    }

    @Test
    void workDayUsesKoreanMidnight() {
        var rules = new CivilRules(Map.of(), Duration.ofMinutes(5), ZoneId.of("Asia/Seoul"));
        assertEquals(LocalDate.of(2026, 12, 17), rules.day(Instant.parse("2026-12-16T15:00:00Z")));
        assertEquals(LocalDate.of(2026, 12, 16), rules.day(Instant.parse("2026-12-16T14:59:59Z")));
    }

    @Test
    void onlyAHeadKeepsDutyItemsWhenTheAgencySaysSo() {
        var items = List.of("shktown:civil_aed", "shktown:medical_syringe_119");
        var medical = new CivilRules.Duty(3, 3, 50_000, 10, false, Duration.ofMinutes(5), true, 3,
                "medical", "119 공금", Set.of("chief"), Set.of("chief"), Set.of(), items, true, true);
        var police = new CivilRules.Duty(3, 3, 50_000, 10, false, Duration.ofMinutes(5), true, 3,
                "police", "경찰 공금", Set.of("chief"), Set.of("chief"), Set.of(), items, true, false);

        assertEquals(List.of(), medical.itemsToRemove(true), "의료청장은 퇴근해도 [의료] 물품을 지닌다 (타.④)");
        assertEquals(items, medical.itemsToRemove(false));
        assertEquals(items, police.itemsToRemove(true), "설정하지 않은 기관은 기관장도 회수");
    }

    @Test
    void ownInventoryOnlyItemsComeFromAgenciesThatAskForIt() {
        var chief = new CivilRules.Rank("chief", "청장", 0, 155_000, 0);
        var medical = new CivilRules.Duty(3, 3, 0, 10, false, Duration.ZERO, true, 3, "medical", "119 공금",
                Set.of(), Set.of(), Set.of(), List.of("shktown:civil_aed"), true, true);
        var police = new CivilRules.Duty(3, 3, 0, 10, false, Duration.ZERO, true, 3, "police", "경찰 공금",
                Set.of(), Set.of(), Set.of(), List.of("shktown:police_radio"), false, false);
        var rules = new CivilRules(Map.of(
                "medical", new CivilRules.Agency("medical", "의료청", List.of(chief), Optional.of(medical)),
                "police", new CivilRules.Agency("police", "경찰청", List.of(chief), Optional.of(police))),
                Duration.ofMinutes(5), ZoneId.of("Asia/Seoul"));

        assertEquals(Set.of("shktown:civil_aed"), rules.ownInventoryOnlyItems(), "경찰 무전기는 거래 규칙만 따른다");
    }

    @Test
    void aFormerHeadLosesTheItemsTheyKeptOffDuty() {
        var chief = new CivilRules.Rank("chief", "청장", 0, 155_000, 0);
        var medical = new CivilRules.Duty(3, 3, 0, 10, false, Duration.ZERO, true, 3, "medical", "119 공금",
                Set.of(), Set.of(), Set.of(), List.of("shktown:civil_aed", "shktown:shared_badge"), true, true);
        var police = new CivilRules.Duty(3, 3, 0, 10, false, Duration.ZERO, true, 3, "police", "경찰 공금",
                Set.of(), Set.of(), Set.of(), List.of("shktown:police_radio", "shktown:shared_badge"), false, false);
        var rules = new CivilRules(Map.of(
                "medical", new CivilRules.Agency("medical", "의료청", List.of(chief), Optional.of(medical)),
                "police", new CivilRules.Agency("police", "경찰청", List.of(chief), Optional.of(police))),
                Duration.ofMinutes(5), ZoneId.of("Asia/Seoul"));

        assertEquals(Set.of("shktown:civil_aed", "shktown:shared_badge"), rules.formerAgencyItems(null),
                "해임(소속 없음): 기관장이 근무 밖에서 가지고 있던 물품을 모두 회수");
        assertEquals(Set.of("shktown:civil_aed"), rules.formerAgencyItems("police"),
                "경찰로 옮김: 옛 기관 물품은 회수하되 새 기관도 쓰는 ID는 남긴다");
        assertEquals(Set.of(), rules.formerAgencyItems("medical"),
                "같은 기관 소속은 근무 규칙(퇴근 회수·기관장 예외)이 다룬다");
    }

    @Test
    void headRanksAreFoundByAgencyAndRankCodeAndUnknownOnesAreNot() {
        // 목적: POL-106 기관장 판정. 기관장급(0급)만 true, 일반 직급·모르는 기관·모르는 직급은 false.
        var rules = new CivilRules(Map.of("medical", new CivilRules.Agency("medical", "의료청", List.of(CHIEF, GP), Optional.empty())),
                Duration.ofMinutes(5), ZoneId.of("Asia/Seoul"));

        assertEquals(true, rules.isHead("medical", "chief"));
        assertEquals(false, rules.isHead("medical", "gp"));
        assertEquals(false, rules.isHead("medical", "nobody"));
        assertEquals(false, rules.isHead("police", "chief"));
        assertEquals(false, rules.isHead(null, null));
    }

    @Test
    void liveSwitchAllowsValuesButNotStructureOthersDependOn() {
        var rules = medicalOnly(DUTY, CHIEF, GP);
        var paid = new CivilRules.Rank("gp", "일반의", 7, 130_000, 5);
        var added = new CivilRules.Rank("intern", "수련의", 7, 90_000, 0);
        assertEquals(List.of(), rules.cannotSwitchTo(medicalOnly(DUTY, CHIEF, paid, added)), "시급·정원·직급 추가");
        assertEquals(List.of("직급 삭제 medical.gp"), rules.cannotSwitchTo(medicalOnly(DUTY, CHIEF)));
        assertEquals(List.of("근무 여부·공금 계정 변경 medical"), rules.cannotSwitchTo(medicalOnly(null, CHIEF, GP)));
        assertEquals(List.of("기관 삭제 medical"),
                rules.cannotSwitchTo(new CivilRules(Map.of(), Duration.ofMinutes(5), ZoneId.of("Asia/Seoul"))));
    }

    private static CivilRules medicalOnly(CivilRules.Duty duty, CivilRules.Rank... ranks) {
        var all = new ArrayList<>(List.of(ranks));
        all.add(new CivilRules.Rank("senior", "전문의", 1, 150_000, 0));
        return new CivilRules(Map.of("medical", new CivilRules.Agency("medical", "의료청", all,
                Optional.ofNullable(duty))), Duration.ofMinutes(5), ZoneId.of("Asia/Seoul"));
    }
}
