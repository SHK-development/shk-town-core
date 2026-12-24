package kr.shkworld.shktown.service.settings;

import kr.shkworld.shktown.core.common.FontChoices;
import kr.shkworld.shktown.message.Messages;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

/** 글꼴 변경 문구에 내부 ID(galmuri) 대신 표시명(갈무리)이 나오는지 (독립 QA R2, UI-11). */
class PlayerFontNamesTest {
    private static final Messages MESSAGES = Messages.defaults();
    private final PlayerFont font = new PlayerFont(null, null, null, MESSAGES, Clock.systemUTC(),
            new PlayerFont.Rules(new FontChoices(List.of("vanilla", "galmuri"), "vanilla"), Map.of(), "", false));

    private static String plain(Component component) {
        var out = new StringBuilder();
        append(component, out);
        return out.toString();
    }

    private static void append(Component component, StringBuilder out) {
        if (component instanceof TextComponent text) {
            out.append(text.content());
        }
        component.children().forEach(child -> append(child, out));
    }

    @Test
    void changedMessageUsesDisplayNameNotInternalId() {
        var message = plain(MESSAGES.get("ui-font.changed", "font", font.displayName("galmuri")));
        assertEquals("글꼴을 바꿨습니다: 갈무리", message);
        assertFalse(message.contains("galmuri"));
        assertEquals("기본", plain(font.displayName("vanilla")));
    }

    @Test
    void commandAcceptsDisplayNameAndInternalId() {
        assertEquals("galmuri", font.fromInput("갈무리"));
        assertEquals("vanilla", font.fromInput("기본"));
        assertEquals("galmuri", font.fromInput("galmuri"));
        assertNull(font.fromInput("굴림"));
    }

    @Test
    void unnamedFontFallsBackToId() {
        assertEquals("pixel", plain(font.displayName("pixel")));
    }
}
