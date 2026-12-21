package kr.shkworld.shktown.command;

import kr.shkworld.shktown.core.audit.AdminReasons;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 관리 명령의 사유 자리 탭 완성 (POL-101, operations.md 8.2). */
class CommandTabsReasonTest {
    @BeforeEach
    void reasons() {
        CommandTabs.useReasons(new AdminReasons(Map.of(
                "treasury", List.of("장부 보정", "예산 배정"),
                "stop", List.of("정기 재시작"),
                "vitals", List.of("상황극 연출"),
                "common", List.of("시험"))));
    }

    @AfterEach
    void reset() {
        CommandTabs.useReasons(new AdminReasons(Map.of()));
    }

    @Test
    void theReasonPositionSuggestsTheGroupReasonsThenTheCommonOnes() {
        assertEquals(List.of("장부 보정", "예산 배정", "시험"), complete("shktreasury", "deposit", "treasury", "100", ""));
    }

    @Test
    void aReasonWithSpacesIsCompletedWordByWord() {
        // 목적: 공백이 든 대표 사유도 앞 단어를 친 뒤 남은 부분만 제안해 인자가 겹치지 않는다.
        assertEquals(List.of("장부 보정"), complete("shktreasury", "deposit", "treasury", "100", "장부"));
        assertEquals(List.of("보정"), complete("shktreasury", "deposit", "treasury", "100", "장부", "보"));
    }

    @Test
    void everyArgumentAfterTheReasonStartIsStillTheReason() {
        assertEquals(List.of(), complete("shktreasury", "deposit", "treasury", "100", "직접", "입력", ""));
        assertEquals(List.of("정기 재시작", "시험"), complete("shkstop", "cancel", ""));
    }

    @Test
    void shutdownReasonCanStartAtTheFirstArgument() {
        // 목적(QA 038-4): /shkstop <사유...>는 첫 인자부터 사유다. 하위 명령 후보와 함께 사유도 보인다.
        assertEquals(List.of("cancel", "status", "정기 재시작", "시험"), complete("shkstop", ""));
        assertEquals(List.of("정기 재시작"), complete("shkstop", "정기"));
        assertEquals(List.of("재시작"), complete("shkstop", "정기", ""));
        assertEquals(List.of(), complete("shkstop", "status", ""));
    }

    @Test
    void buffReasonFollowsTheSeconds() {
        assertEquals(List.of("상황극 연출", "시험"), complete("shkvitals", "buff", "Steve", "speed", "60", ""));
    }

    @Test
    void argumentsBeforeTheReasonKeepTheirOwnCandidates() {
        assertEquals(List.of("treasury"), complete("shktreasury", "deposit", ""));
        assertEquals(List.of(), complete("shktreasury", "deposit", "treasury", ""));
    }

    @Test
    void professionalGradeSuggestsLicensesThenGradeCodesThenTheReason() {
        // 목적: /shkpro grade <플레이어> <라이센스> <등급> <사유...>: 등급 코드 칸과 그 뒤 사유 칸이 구분된다.
        var licenses = complete("shkpro", "grade", "Steve", "");
        org.junit.jupiter.api.Assertions.assertTrue(licenses.contains("woodworking") && !licenses.contains("fishing"), licenses.toString());
        var grades = complete("shkpro", "grade", "Steve", "woodworking", "");
        assertEquals(kr.shkworld.shktown.core.license.ProfessionalGrade.values().length, grades.size());
        assertEquals(List.of("시험"), complete("shkpro", "grade", "Steve", "woodworking", grades.get(0), ""));
    }

    private static List<String> complete(String command, String... args) {
        return CommandTabs.completers().get(command).onTabComplete(sender(), null, command, args);
    }

    private static CommandSender sender() {
        return (CommandSender) Proxy.newProxyInstance(CommandSender.class.getClassLoader(),
                new Class<?>[]{CommandSender.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "hasPermission", "isOp" -> true;
                    case "hashCode" -> 1;
                    case "equals" -> proxy == args[0];
                    case "toString" -> "sender";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }
}
