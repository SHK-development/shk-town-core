package kr.shkworld.shktown.message;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MessagesTest {
    /** 코드의 문구 키 리터럴. 키는 common.* 또는 living.*로 시작한다. */
    private static final Pattern KEY = Pattern.compile("\"((?:common|living)\\.[a-z][a-z.-]*)\"");
    private static final Messages DEFAULTS = Messages.defaults();

    /** 테스트 클래스패스의 Adventure 버전이 섞여 있어 PlainTextComponentSerializer 대신 직접 이어 붙인다. */
    private static String plain(String key, Object... placeholders) {
        var out = new StringBuilder();
        append(DEFAULTS.get(key, placeholders), out);
        return out.toString();
    }

    private static void append(Component component, StringBuilder out) {
        if (component instanceof TextComponent text) {
            out.append(text.content());
        }
        component.children().forEach(child -> append(child, out));
    }

    @Test
    void everyKeyUsedInCodeExistsInDefaultMessages() throws IOException {
        var missing = new TreeSet<String>();
        try (var files = Files.walk(Path.of("src/main/java"))) {
            for (var file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                var matcher = KEY.matcher(Files.readString(file, StandardCharsets.UTF_8));
                while (matcher.find()) {
                    if (!DEFAULTS.keys().contains(matcher.group(1))) {
                        missing.add(matcher.group(1) + " (" + file.getFileName() + ")");
                    }
                }
            }
        }
        assertTrue(missing.isEmpty(), "messages.yml에 없는 키: " + missing);
    }

    @Test
    void 키_이름이_YAML_불리언_낱말이_아니고_개인_설정_문구가_있다() {
        // YAML 1.1은 on/off/yes/no 키를 true/false로 읽어 키가 사라진다 (prefs.off가 실제로 그랬다).
        var booleanWords = java.util.Set.of("on", "off", "yes", "no", "true", "false", "y", "n");
        for (var key : DEFAULTS.keys()) {
            for (var part : key.split("\\.")) {
                assertTrue(!booleanWords.contains(part.toLowerCase()), "YAML 불리언으로 읽히는 키 이름: " + key);
            }
        }
        for (var key : new String[]{"prefs.turned-on", "prefs.turned-off", "prefs.save-failed", "settings.unknown"}) {
            assertTrue(DEFAULTS.keys().contains(key), key);
        }
        for (var name : new String[]{"hud", "bgm", "sfx", "hints"}) {
            assertTrue(DEFAULTS.keys().contains("prefs." + name + ".title"), name);
            assertTrue(DEFAULTS.keys().contains("prefs." + name + ".desc"), name);
        }
    }

    @Test
    void everyDefaultTemplateIsValidMiniMessage() {
        // get()은 해석할 수 없는 문구면 예외를 낸다. 빈 문구도 막는다.
        for (var key : DEFAULTS.keys()) {
            assertTrue(!plain(key).isBlank(), key);
        }
    }

    @Test
    void escapedAnglesAndPlaceholdersRenderOriginalText() {
        assertEquals("사용법: /벌목 <STATUS|BUY>", plain("living.job.usage", "command", "벌목", "choices", "STATUS|BUY"));
        assertEquals("사용법: /농지, /농지 서류구매 <1|2>", plain("living.farming.plot-usage"));
        assertEquals("사용법: /농지관리 정보 <농지ID>, /농지관리 회수 <농지ID> <사유...>", plain("living.farming.admin-usage"));
        assertEquals("벌목 3급 · 120 XP", plain("living.job.status", "job", "벌목", "grade", 3, "xp", 120));
        // 2차 검수: 튜토리얼 안내는 실제 지급한 라이센스만 보여 주고 농사·도축을 적지 않는다
        var completed = plain("tutorial.completed", "licenses", "벌목·채광·낚시");
        assertTrue(completed.contains("생활 라이센스(벌목·채광·낚시)를 받았습니다"), completed);
        assertFalse(completed.contains("농사") || completed.contains("도축"), completed);
        assertFalse(plain("tutorial.completed-none").contains("받았습니다."));
    }

    @Test
    void placeholderValuesAreNotParsedAsTags() {
        assertEquals("소유자: <red>Steve (양도 불가)", plain("living.farming.deed-lore", "owner", "<red>Steve"));
    }

    @Test
    void 문구_조각을_자리표시자로_넘기면_내용이_그대로_들어간다() {
        // CORE-12: Component를 String.valueOf로 넣으면 "TextComponentImpl{...}"가 채팅에 나왔다.
        var text = plain("prefs.turned-on", "name", DEFAULTS.get("prefs.sfx.title"));
        assertTrue(!text.contains("TextComponentImpl") && !text.contains("{"), text);
        assertTrue(text.contains(plain("prefs.sfx.title")), text);
    }

    @Test
    void missingKeyShowsKeyName() {
        assertEquals("living.none", plain("living.none"));
    }
}
