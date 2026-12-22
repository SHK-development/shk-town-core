package kr.shkworld.shktown.service.transit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import kr.shkworld.shktown.message.Messages;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import org.junit.jupiter.api.Test;

class TaxiMapMessagesTest {
    private static final List<String> KEYS = List.of("close", "title", "title-zone", "title-confirm", "tab.building", "tab.stand",
            "tab.bus", "hub", "rail", "zone-count", "zone-tooltip", "guide-1", "guide-2", "here", "empty", "fare-rule",
            "fare-rule-wait", "whole-map", "pick", "tooltip-distance", "tooltip-fare", "distance", "fare", "move",
            "distance-value", "fare-value", "move-now", "move-wait", "again", "pay", "pay-tooltip", "pay-tooltip-wait",
            "pay-guide", "pay-guide-wait", "no-funds", "cooldown", "fare-changed", "gone", "away");

    @Test
    void screenTextsExistAndFillEveryPlaceholder() {
        // 목적: 화면에 문구 키나 <이름>이 그대로 보이는 것을 막는다.
        var messages = Messages.defaults();
        for (var key : KEYS) {
            assertTrue(messages.keys().contains("taxi-map." + key), "문구 없음: " + key);
            var text = plain(messages.get("taxi-map." + key, "zone", "항구", "count", 1,
                    "base", 1, "per-block", 1, "seconds", 1, "distance", 1, "fare", 1, "time", "1초"));
            assertFalse(text.contains("<"), key + ": " + text);
        }
    }

    /** 테스트 클래스패스의 Adventure 버전이 섞여 있어 PlainTextComponentSerializer 대신 직접 이어 붙인다 (MessagesTest와 같음). */
    private static String plain(Component component) {
        var out = new StringBuilder(component instanceof TextComponent text ? text.content() : "");
        component.children().forEach(child -> out.append(plain(child)));
        return out.toString();
    }
}
