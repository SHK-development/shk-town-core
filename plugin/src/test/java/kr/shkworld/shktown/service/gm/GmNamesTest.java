package kr.shkworld.shktown.service.gm;

import kr.shkworld.shktown.core.civil.CivilRules;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 확인 화면의 버튼 값: 코드 옆에 한국어 이름을 붙이고, 모르는 값은 코드 그대로 보인다. */
class GmNamesTest {
    private static final CivilRules CIVIL = new CivilRules(Map.of("culture", new CivilRules.Agency("culture", "문화부",
            List.of(new CivilRules.Rank("team", "팀장", 0, 0, 0)), Optional.empty())), Duration.ofMinutes(5),
            ZoneId.of("Asia/Seoul"));
    private final GmNames names = new GmNames(id -> id.equals("woodcutting") ? Optional.of("벌목") : Optional.empty(),
            () -> CIVIL);

    @Test
    void namesLicensesAgenciesAndRanksOfThatAgency() {
        assertEquals(List.of("벌목(woodcutting)"), names.show(List.of("license"), List.of("woodcutting")));
        assertEquals(List.of("문화부(culture)", "팀장(team)"), names.show(List.of("agency", "rank"), List.of("culture", "team")));
    }

    @Test
    void unknownValuesAndUnnamedSlotsStayAsCodes() {
        assertEquals(List.of("rocket"), names.show(List.of("license"), List.of("rocket")));
        assertEquals(List.of("police", "team"), names.show(List.of("agency", "rank"), List.of("police", "team")));
        // names가 짧으면 나머지 값은 그대로
        assertEquals(List.of("벌목(woodcutting)", "3"), names.show(List.of("license"), List.of("woodcutting", "3")));
        // 공무직이 꺼져 있으면 기관·직급 이름이 없다
        var off = new GmNames(id -> Optional.empty(), () -> null);
        assertEquals(List.of("culture", "team"), off.show(List.of("agency", "rank"), List.of("culture", "team")));
    }
}
