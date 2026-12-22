package kr.shkworld.shktown.command.admin;

import org.bukkit.configuration.Configuration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * 개발 서버 테스트 계정 프리셋 (config {@code dev-commands.presets}). 이름마다 콘솔 명령 틀의 목록이며
 * {@code /shkdev preset <이름> <대상> <사유...>}가 순서대로 실행한다.
 *
 * <ul>
 *   <li>자리표시: {@code {target}} 대상 이름, {@code {target-uuid}} 대상 UUID, {@code {reason}} 실행자가 쓴 사유.</li>
 *   <li>{@code '@이름'} 한 줄은 다른 프리셋의 줄을 그 자리에 펼친다 (예: P2가 P1을 포함). 돈은 줄마다 더해지므로 포함한
 *       프리셋의 돈도 더해진다.</li>
 *   <li>{@code {reason}}으로 끝나는 틀은 SHK 관리 명령이라 명령이 스스로 운영 행위 기록을 남긴다 (GM 화면 동작과 같은
 *       약속, {@code gm.actions}). 그 밖의 줄은 실행기가 줄마다 기록한다.</li>
 * </ul>
 *
 * 잘못된 프리셋(이름·줄·참조 오류)은 경고를 남기고 그 프리셋만 뺀다. 나머지는 쓴다.
 */
final class DevPresets {
    static final String CONFIG_PATH = "dev-commands.presets";
    static final String REASON = "{reason}";
    private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9_-]*");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{[^{}]*}");
    private static final List<String> PLACEHOLDERS = List.of("{target}", "{target-uuid}", REASON);
    /** 하위 명령과 겹치는 이름. */
    private static final List<String> RESERVED = List.of("list", "reset");
    private static final int MAX_DEPTH = 8;

    /**
     * 실행기 설정 (config {@code dev-commands.preset-options}). settle-ticks: 단계를 시작한 뒤 비동기 작업이 시작되길 기다리는
     * 틱, timeout-ticks: 비동기 작업이 끝나길 기다리는 최대 틱, capture-output: 명령이 보내는 문구를 실행자에게 보여 줄지.
     */
    record Options(long settleTicks, long timeoutTicks, boolean captureOutput) {
        static Options load(Configuration config) {
            var path = "dev-commands.preset-options.";
            return new Options(Math.max(0, Math.min(40, config.getLong(path + "settle-ticks", 2))),
                    Math.max(20, Math.min(2400, config.getLong(path + "timeout-ticks", 200))),
                    config.getBoolean(path + "capture-output", true));
        }
    }

    private final Map<String, List<String>> presets;

    private DevPresets(Map<String, List<String>> presets) {
        this.presets = presets;
    }

    static DevPresets empty() {
        return new DevPresets(Map.of());
    }

    /**
     * config에서 읽는다. 이미 만들어진 서버 config.yml에는 이 구간이 없는데, 그때 Bukkit은 JAR 기본값이 아니라 빈 구간을
     * 준다. 파일에 구간이 없으면 JAR 기본 프리셋을 쓴다 (AdminAudit의 사유 목록과 같은 처리).
     */
    static DevPresets load(Configuration config, Consumer<String> warn) {
        var source = config.isSet(CONFIG_PATH) || config.getDefaults() == null ? config : config.getDefaults();
        var section = source.getConfigurationSection(CONFIG_PATH);
        var raw = new LinkedHashMap<String, List<String>>();
        if (section != null) {
            for (var name : section.getKeys(false)) {
                raw.put(name, section.getStringList(name));
            }
        }
        return parse(raw, warn);
    }

    static DevPresets parse(Map<String, List<String>> raw, Consumer<String> warn) {
        var out = new LinkedHashMap<String, List<String>>();
        for (var entry : raw.entrySet()) {
            try {
                out.put(entry.getKey(), expand(entry.getKey(), raw, 0));
            } catch (IllegalArgumentException error) {
                warn.accept(CONFIG_PATH + "." + entry.getKey() + "을(를) 쓰지 않습니다: " + error.getMessage());
            }
        }
        return new DevPresets(java.util.Collections.unmodifiableMap(out));
    }

    private static List<String> expand(String name, Map<String, List<String>> raw, int depth) {
        if (!NAME.matcher(name).matches() || RESERVED.contains(name)) {
            throw new IllegalArgumentException("이름은 영문 소문자·숫자·-·_만 쓰고 list·reset은 쓸 수 없습니다.");
        }
        if (depth > MAX_DEPTH) {
            throw new IllegalArgumentException("@포함이 순환하거나 " + MAX_DEPTH + "단계보다 깊습니다.");
        }
        var lines = raw.get(name);
        if (lines == null || lines.isEmpty()) {
            throw new IllegalArgumentException("줄이 없습니다.");
        }
        var out = new ArrayList<String>();
        for (var line : lines) {
            var text = line == null ? "" : line.strip();
            if (text.startsWith("@")) {
                var included = text.substring(1);
                if (!raw.containsKey(included)) {
                    throw new IllegalArgumentException("포함한 프리셋이 없습니다: " + text);
                }
                out.addAll(expand(included, raw, depth + 1));
                continue;
            }
            validateLine(text);
            out.add(text);
        }
        return List.copyOf(out);
    }

    private static void validateLine(String text) {
        if (text.isEmpty() || text.startsWith("/") || text.startsWith("#")) {
            throw new IllegalArgumentException("명령 줄은 비어 있거나 /·#로 시작할 수 없습니다: '" + text + "'");
        }
        var matcher = PLACEHOLDER.matcher(text);
        while (matcher.find()) {
            if (!PLACEHOLDERS.contains(matcher.group())) {
                throw new IllegalArgumentException("알 수 없는 자리표시 " + matcher.group() + " (가능: "
                        + String.join(", ", PLACEHOLDERS) + "): " + text);
            }
        }
    }

    List<String> names() {
        return List.copyOf(presets.keySet());
    }

    Optional<List<String>> lines(String name) {
        return Optional.ofNullable(presets.get(name));
    }

    /** {@code {reason}}으로 끝나는 틀: SHK 관리 명령이 스스로 운영 행위를 기록한다. */
    static boolean selfAudited(String template) {
        return template.endsWith(REASON);
    }

    /** 사유는 마지막에 넣는다: 사유 글에 들어 있는 {@code {target}} 같은 글자는 다시 바뀌지 않는다. */
    static String render(String template, String target, UUID targetId, String reason) {
        return template.replace("{target-uuid}", targetId.toString()).replace("{target}", target)
                .replace(REASON, reason);
    }
}
