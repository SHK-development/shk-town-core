package kr.shkworld.shktown.message;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 문구 자리표시자 검사 (PM 지시 2026-12-17, 문구 70곳이 {@code {이름}} 형식이라 값이 그대로 보였던 결함의 재발 방지).
 *
 * <p>문구는 MiniMessage라 자리표시자는 {@code <이름>}이고, 값을 넘기지 않은 자리표시자는 화면에 {@code <이름>} 글자 그대로
 * 나온다. 그래서 두 가지를 막는다:
 * <ol>
 *   <li>{@code {이름}} 형식 (자리표시자로 해석되지 않는다)</li>
 *   <li>코드가 문구 키를 리터럴로 넘기는 호출({@code get("키", "이름", 값, ...)})에서, 문구의 자리표시자 중 어느 호출도
 *       넘기지 않는 것</li>
 * </ol>
 * 키나 자리표시자 이름을 변수로 넘기는 호출은 정적으로 알 수 없어 건너뛴다. 넘겼지만 문구가 쓰지 않는 값은 해가 없어 허용한다.
 */
class MessagePlaceholdersTest {
    private static final Pattern BRACE = Pattern.compile("(?<!\\\\)\\{[A-Za-z_-]+}");
    private static final Pattern TAG = Pattern.compile("(?<!\\\\)<([a-z0-9_-]+)(?::[^>]*)?>");
    private static final Pattern LITERAL = Pattern.compile("\"([a-z][a-z0-9_.-]*)\"");
    private static final Pattern STRING = Pattern.compile("\"[^\"]*\"");
    /** MiniMessage 기본 태그 (자리표시자가 아니다). */
    private static final Set<String> STANDARD = Set.of("black", "dark_blue", "dark_green", "dark_aqua", "dark_red",
            "dark_purple", "gold", "gray", "grey", "dark_gray", "dark_grey", "blue", "green", "aqua", "red", "light_purple",
            "yellow", "white", "color", "colour", "c", "bold", "b", "italic", "i", "em", "underlined", "u", "strikethrough",
            "st", "obfuscated", "obf", "reset", "click", "hover", "key", "keybind", "lang", "translate", "tr", "insert",
            "insertion", "font", "gradient", "rainbow", "transition", "newline", "br", "selector", "sel", "score", "nbt",
            "data", "pride", "shadow", "sprite", "head",
            // CraftEngine이 화면 제목을 보낼 때 바꾸는 태그 (리소스팩 그림)
            "image", "shift");

    private static Map<String, String> templates() throws IOException {
        var yaml = YamlConfiguration.loadConfiguration(Files.newBufferedReader(
                Path.of("src/main/resources/messages.yml"), StandardCharsets.UTF_8));
        var result = new HashMap<String, String>();
        for (var key : yaml.getKeys(true)) {
            if (yaml.isString(key)) {
                result.put(key, yaml.getString(key));
            }
        }
        return result;
    }

    @Test
    void noBraceStylePlaceholders() throws IOException {
        var bad = new TreeSet<String>();
        templates().forEach((key, template) -> {
            if (BRACE.matcher(template).find()) {
                bad.add(key + ": " + template);
            }
        });
        assertTrue(bad.isEmpty(), "{이름} 형식은 자리표시자가 아니다. <이름>을 쓴다: " + bad);
    }

    /** 창 제목의 기본색(어두운 회색)이 그림에 곱해지지 않게 한다. */
    @Test
    void picturesAreDrawnInWhite() throws IOException {
        var bad = new TreeSet<String>();
        templates().forEach((key, template) -> {
            if (template.contains("<image:") && !template.startsWith("<white>")) {
                bad.add(key + ": " + template);
            }
        });
        assertTrue(bad.isEmpty(), "그림 앞에 <white>가 없어 어둡게 보인다: " + bad);
    }

    @Test
    void everyPlaceholderInATemplateIsPassedByItsLiteralCallSites() throws IOException {
        var templates = templates();
        var passed = new HashMap<String, Set<String>>();
        var dynamic = new HashSet<String>();
        try (var files = Files.walk(Path.of("src/main/java"))) {
            for (var file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                collect(Files.readString(file, StandardCharsets.UTF_8), templates.keySet(), passed, dynamic);
            }
        }
        var missing = new TreeSet<String>();
        passed.forEach((key, names) -> {
            if (dynamic.contains(key)) {
                return;
            }
            var matcher = TAG.matcher(templates.get(key));
            while (matcher.find()) {
                var name = matcher.group(1);
                if (!STANDARD.contains(name) && !names.contains(name)) {
                    missing.add(key + " <" + name + ">");
                }
            }
        });
        assertTrue(missing.isEmpty(), "코드가 넘기지 않는 자리표시자 (화면에 글자 그대로 나온다): " + missing);
    }

    /** 문구 키 리터럴이 호출의 첫 인자인 곳마다, 뒤따르는 이름 인자(홀수 번째)를 모은다. */
    private static void collect(String source, Set<String> keys, Map<String, Set<String>> passed, Set<String> dynamic) {
        var matcher = LITERAL.matcher(source);
        while (matcher.find()) {
            var key = matcher.group(1);
            if (!keys.contains(key)) {
                continue;
            }
            int open = matcher.start() - 1;
            while (open >= 0 && Character.isWhitespace(source.charAt(open))) {
                open--;
            }
            if (open < 0 || source.charAt(open) != '(') {
                continue;
            }
            var args = arguments(source, open);
            if (args.isEmpty() || !args.getFirst().equals("\"" + key + "\"")) {
                continue;
            }
            var names = passed.computeIfAbsent(key, k -> new HashSet<>());
            var rest = args.subList(1, args.size());
            if (rest.size() % 2 != 0) {
                dynamic.add(key);
            }
            for (int i = 0; i < rest.size(); i += 2) {
                var name = rest.get(i);
                if (STRING.matcher(name).matches()) {
                    names.add(name.substring(1, name.length() - 1));
                } else {
                    dynamic.add(key);
                }
            }
        }
    }

    /** {@code open} 위치의 여는 괄호부터 짝이 맞는 닫는 괄호까지, 최상위 쉼표로 나눈 인자. */
    private static List<String> arguments(String source, int open) {
        var result = new ArrayList<String>();
        var current = new StringBuilder();
        int depth = 0;
        char quote = 0;
        for (int i = open; i < source.length(); i++) {
            char ch = source.charAt(i);
            if (quote != 0) {
                current.append(ch);
                if (ch == '\\' && i + 1 < source.length()) {
                    current.append(source.charAt(++i));
                } else if (ch == quote) {
                    quote = 0;
                }
            } else if (ch == '"' || ch == '\'') {
                quote = ch;
                current.append(ch);
            } else if (ch == '(' || ch == '[' || ch == '{') {
                if (depth++ > 0) {
                    current.append(ch);
                }
            } else if (ch == ')' || ch == ']' || ch == '}') {
                if (--depth == 0) {
                    result.add(current.toString().strip());
                    return result;
                }
                current.append(ch);
            } else if (ch == ',' && depth == 1) {
                result.add(current.toString().strip());
                current.setLength(0);
            } else {
                current.append(ch);
            }
        }
        return result;
    }
}
