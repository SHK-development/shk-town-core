package kr.shkworld.shktown.core.audit;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AdminAuditRulesTest {
    @Test
    void reasonIsRequiredAndBounded() {
        assertEquals(AdminReason.Problem.MISSING, AdminReason.problem(null));
        assertEquals(AdminReason.Problem.MISSING, AdminReason.problem("   "));
        assertEquals(AdminReason.Problem.NONE, AdminReason.problem("보상 지급"));
        assertEquals(AdminReason.Problem.NONE, AdminReason.problem("가".repeat(AdminReason.MAX_LENGTH)));
        assertEquals(AdminReason.Problem.TOO_LONG, AdminReason.problem("가".repeat(AdminReason.MAX_LENGTH + 1)));
        // 이모지는 UTF-16 2자: H2 열(UTF-16 길이)도 넘지 않게 센다
        assertEquals(AdminReason.Problem.NONE, AdminReason.problem("😀".repeat(AdminReason.MAX_LENGTH / 2)));
        assertEquals(AdminReason.Problem.TOO_LONG, AdminReason.problem("😀".repeat(AdminReason.MAX_LENGTH / 2) + "가"));
    }

    @Test
    void optionalCountsBeforeTheReasonNeedTheirUnit() {
        // 목적(QA 038-5): 숫자로 시작하는 사유를 만료 일수·횟수로 읽지 않는다. 단위를 붙인 값만 선택 인자다.
        assertEquals(java.util.OptionalLong.of(7), AdminReason.unitCount("7일", "일", "d"));
        assertEquals(java.util.OptionalLong.of(30), AdminReason.unitCount("30D", "일", "d"));
        assertEquals(java.util.OptionalLong.of(0), AdminReason.unitCount("0일", "일", "d"));
        assertEquals(java.util.OptionalLong.empty(), AdminReason.unitCount("2026", "일", "d"));
        assertEquals(java.util.OptionalLong.empty(), AdminReason.unitCount("일", "일", "d"));
        assertEquals(java.util.OptionalLong.empty(), AdminReason.unitCount("-3일", "일", "d"));
        assertEquals(java.util.OptionalLong.empty(), AdminReason.unitCount("한일", "일", "d"));
        assertEquals(java.util.OptionalLong.empty(), AdminReason.unitCount("9".repeat(19) + "일", "일", "d"));
        assertEquals(java.util.OptionalLong.empty(), AdminReason.unitCount(null, "회"));
    }

    @Test
    void joinReadsTrailingArgumentsAndCollapsesSpaces() {
        var args = new String[] {"give", "Steve", "100", " 버그", "", "보상 "};
        assertEquals("버그 보상", AdminReason.join(args, 3));
        assertEquals("", AdminReason.join(args, 6));
    }

    @Test
    void actionRequiresValidReasonAndGroupedKey() {
        var actor = new AdminAction.Actor(AdminAction.ActorType.PLAYER, UUID.randomUUID(), "GM");
        var ok = new AdminAction(actor, AdminAction.COMMAND, "credit.give", null, "Steve", "+100 CD", "0", "100",
                "버그 보상", 1L);
        assertEquals("credit", ok.group());
        assertThrows(IllegalArgumentException.class, () -> new AdminAction(actor, AdminAction.COMMAND, "credit.give",
                null, "Steve", "+100 CD", null, null, " ", 1L));
        assertThrows(IllegalArgumentException.class, () -> new AdminAction(actor, AdminAction.COMMAND, "credit",
                null, "Steve", "+100 CD", null, null, "버그 보상", 1L));
        assertThrows(NullPointerException.class,
                () -> new AdminAction.Actor(AdminAction.ActorType.PLAYER, null, "GM"));
    }

    @Test
    void reasonsCombineGroupAndCommonWithoutDuplicates() {
        var reasons = new AdminReasons(Map.of(
                "credit", List.of("버그 보상", "이벤트 보상", " "),
                AdminReasons.COMMON, List.of("테스트", "버그 보상")));
        assertEquals(List.of("버그 보상", "이벤트 보상", "테스트"), reasons.forAction("credit.give"));
        assertEquals(List.of("테스트", "버그 보상"), reasons.forAction("vitals.set"));
    }

    @Test
    void completesMultiWordReasonsFromTypedPrefix() {
        var reasons = new AdminReasons(Map.of("credit", List.of("버그 보상", "버그 회수", "이벤트 보상")));
        assertEquals(List.of("버그 보상", "버그 회수", "이벤트 보상"),
                reasons.complete("credit.give", new String[] {"give", "Steve", "100", ""}, 3));
        assertEquals(List.of("버그 보상", "버그 회수"),
                reasons.complete("credit.give", new String[] {"give", "Steve", "100", "버"}, 3));
        assertEquals(List.of("보상"),
                reasons.complete("credit.give", new String[] {"give", "Steve", "100", "버그", "보"}, 3));
        assertEquals(List.of(), reasons.complete("credit.give", new String[] {"give", "Steve"}, 3));
    }
}
