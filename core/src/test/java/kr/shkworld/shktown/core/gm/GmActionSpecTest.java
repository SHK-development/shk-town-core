package kr.shkworld.shktown.core.gm;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** GM 동작 틀: 잘못된 설정은 켜기 전에 막고, 명령 줄에는 정해진 자리만 채운다. */
class GmActionSpecTest {
    private static GmActionSpec spec(String command, GmActionSpec.Audit audit, GmActionSpec.Input input) {
        return new GmActionSpec("act", null, null, command, audit, "bank", null, input, null);
    }

    @Test
    void rendersTargetArgumentsInputAndReason() {
        var spec = new GmActionSpec("civil-appoint", "공무직 임명", "{1} {2} 임명", "shkcivil 임명 {target} {1} {2} {reason}",
                GmActionSpec.Audit.COMMAND, "civil", null, GmActionSpec.Input.NONE, null);

        assertEquals(2, spec.arguments());
        assertEquals("shkcivil 임명 Steve 경찰청 청장 인사 이동",
                spec.render("Steve", List.of("경찰청", "청장"), null, "인사 이동"));
        assertEquals("경찰청 청장 임명", spec.describe(List.of("경찰청", "청장"), null));
        assertEquals("shkcivil", spec.commandName());
        assertEquals("gm.civil-appoint", spec.actionKey());
    }

    @Test
    void numberInputIsGroupedOnlyInTheShownContent() {
        var spec = new GmActionSpec("money-give", "소지금 지급", "소지금 {input}원 지급",
                "shkbank reward {target} {input} admin {reason}", GmActionSpec.Audit.COMMAND, "bank", null,
                GmActionSpec.Input.NUMBER, "지급할 금액");

        assertEquals("소지금 10,000원 지급", spec.describe(List.of(), "10000"));
        // 입력 안내는 숫자를 받기 전에 보인다: 빈칸 대신 ?로
        assertEquals("소지금 ?원 지급", spec.describe(List.of(), null));
        assertEquals("shkbank reward Steve 10000 admin 이벤트 보상", spec.render("Steve", List.of(), "10000", "이벤트 보상"));
    }

    @Test
    void guiActionRendersWithoutReasonAndDefaultsLabelAndContent() {
        var spec = spec("invsee {target}", GmActionSpec.Audit.GUI, GmActionSpec.Input.NONE);

        assertEquals("invsee Steve", spec.render("Steve", List.of(), null, "신고 확인"));
        assertEquals("act", spec.label());
        assertEquals("act", spec.content());
        assertEquals("", spec.permission());
        assertEquals(0, spec.arguments());
    }

    @Test
    void rejectsUnsafeOrInconsistentTemplates() {
        // 대상 자리가 없으면 GM이 조회 중인 대상과 다른 사람에게 실행될 수 있다
        assertThrows(IllegalArgumentException.class, () -> spec("shkbank reward Steve 1 admin {reason}",
                GmActionSpec.Audit.COMMAND, GmActionSpec.Input.NONE));
        assertThrows(IllegalArgumentException.class, () -> spec("/invsee {target}",
                GmActionSpec.Audit.GUI, GmActionSpec.Input.NONE));
        // SHK 명령은 사유가 끝에 있어야 명령이 사유를 읽는다
        assertThrows(IllegalArgumentException.class, () -> spec("shkbank take {target} {reason} {input}",
                GmActionSpec.Audit.COMMAND, GmActionSpec.Input.NUMBER));
        // 기성 플러그인 명령에 사유를 넣으면 인자로 잘못 들어간다
        assertThrows(IllegalArgumentException.class, () -> spec("invsee {target} {reason}",
                GmActionSpec.Audit.GUI, GmActionSpec.Input.NONE));
        assertThrows(IllegalArgumentException.class, () -> spec("shkbank take {target} 1 {reason}",
                GmActionSpec.Audit.COMMAND, GmActionSpec.Input.NUMBER));
        assertThrows(IllegalArgumentException.class, () -> spec("shkbank take {target} {input} {reason}",
                GmActionSpec.Audit.COMMAND, GmActionSpec.Input.NONE));
        assertThrows(IllegalArgumentException.class, () -> new GmActionSpec("bad id", null, null, "tp {target}",
                GmActionSpec.Audit.GUI, "teleport", null, GmActionSpec.Input.NONE, null));
        assertThrows(IllegalArgumentException.class, () -> new GmActionSpec("tp", null, null, "tp {target}",
                GmActionSpec.Audit.GUI, " ", null, GmActionSpec.Input.NONE, null));
    }

    @Test
    void viewOnlyActionsNeedNoReasonAndTakeNoInput() {
        var seen = new GmActionSpec("seen", "마지막 접속", null, "seen {target}", GmActionSpec.Audit.NONE, null,
                "essentials.seen", GmActionSpec.Input.NONE, null);
        assertEquals("seen Steve", seen.render("Steve", List.of(), null, null));
        assertEquals("", seen.reasons());
        assertThrows(IllegalArgumentException.class, () -> spec("seen {target} {reason}",
                GmActionSpec.Audit.NONE, GmActionSpec.Input.NONE));
        assertThrows(IllegalArgumentException.class, () -> spec("seen {target} {input}",
                GmActionSpec.Audit.NONE, GmActionSpec.Input.NUMBER));
    }

    @Test
    void nameKindsAreCheckedAndRankNeedsAnAgency() {
        var appoint = new GmActionSpec("civil-appoint", null, "{1} {2} 임명", "shkcivil 임명 {target} {1} {2} {reason}",
                GmActionSpec.Audit.COMMAND, "civil", null, GmActionSpec.Input.NONE, null, List.of("agency", "rank"));
        assertEquals(List.of("agency", "rank"), appoint.names());
        assertEquals(List.of(), spec("tp {target}", GmActionSpec.Audit.GUI, GmActionSpec.Input.NONE).names());
        assertThrows(IllegalArgumentException.class, () -> new GmActionSpec("x", null, null, "shklicense give {target} {1} {reason}",
                GmActionSpec.Audit.COMMAND, "license", null, GmActionSpec.Input.NONE, null, List.of("licence")));
        assertThrows(IllegalArgumentException.class, () -> new GmActionSpec("x", null, null, "shkcivil 임명 {target} {1} {reason}",
                GmActionSpec.Audit.COMMAND, "civil", null, GmActionSpec.Input.NONE, null, List.of("rank")));
    }

    @Test
    void buttonArgumentsAreSingleWords() {
        assertTrue(GmActionSpec.validArgument("woodcutting"));
        assertTrue(GmActionSpec.validArgument("경찰청"));
        assertFalse(GmActionSpec.validArgument("a b"));
        assertFalse(GmActionSpec.validArgument("x;op"));
        assertFalse(GmActionSpec.validArgument(""));
        assertFalse(GmActionSpec.validArgument(null));
    }
}
