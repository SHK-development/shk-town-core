package kr.shkworld.shktown.config.reload;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * 서버를 끄지 않고 다시 읽는 설정 파일의 등록소 ({@code /shktown reload}). 기능을 켜는 쪽이 자기가 쓰는 파일마다
 * {@link Part 준비 함수}를 등록한다.
 *
 * <p>한 파일은 전부 바뀌거나 전혀 바뀌지 않는다: 그 파일의 준비 함수가 모두 성공해야 적용하고, 하나라도 실패하면 이전 값을 그대로
 * 쓴다. 준비 함수는 읽기·검증만 하고 바꾸는 일은 {@link Change#apply}에 담는다. 진행 중인 세션과 DB 값은 건드리지 않는다.
 * 메인 스레드에서만 쓴다.
 */
public final class LiveConfigs {
    /** 새 값을 검증하고 적용할 일을 돌려준다. 값이 잘못됐으면 예외. 이 안에서 실제 값을 바꾸면 안 된다. */
    @FunctionalInterface
    public interface Part {
        Change prepare(YamlConfiguration yaml) throws Exception;
    }

    /** 서버 파일을 새로 읽는다 (문법 오류는 예외). */
    @FunctionalInterface
    public interface Reader {
        YamlConfiguration read(String name) throws Exception;
    }

    /**
     * @param apply   검증이 끝난 값을 실제로 바꾸는 일
     * @param restart 파일에서 바뀌었지만 서버를 다시 켜야 반영되는 항목 (바뀌지 않았으면 넣지 않는다)
     */
    public record Change(Runnable apply, List<String> restart) {
        public Change {
            Objects.requireNonNull(apply);
            restart = List.copyOf(restart);
        }

        public static Change of(Runnable apply) {
            return new Change(apply, List.of());
        }
    }

    /** @param error null이면 적용됨 */
    public record Result(String name, String error, List<String> restart) {
        public boolean applied() {
            return error == null;
        }
    }

    private static final class Entry {
        final List<Part> parts = new ArrayList<>();
        boolean locations;
    }

    /** 여러 기능이 키를 나눠 쓰는 플러그인 기본 설정 파일. */
    public static final String CONFIG = "config";

    private final Reader reader;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    /** 서버를 켤 때의 config.yml 값. 다시 읽어도 반영되지 않는 키가 바뀌었는지 비교한다. */
    private final Map<String, String> started;
    /** JAR에 든 config.yml 기본값. 서버 파일에 없는 키는 이 값으로 돌고 있다. */
    private final Map<String, String> defaults;
    /** 마지막으로 적용한 config.yml 값. */
    private Map<String, String> current;
    /** 다시 읽기로 반영되는 config.yml 키 (하위 키 포함). */
    private final Set<String> liveKeys = new LinkedHashSet<>();

    /**
     * @param config       서버를 켤 때의 config.yml
     * @param reloadConfig 검증이 끝난 뒤 {@code plugin.getConfig()}가 새 파일을 보게 하는 일
     */
    public LiveConfigs(Reader reader, ConfigurationSection config, Runnable reloadConfig) {
        this.reader = Objects.requireNonNull(reader);
        this.started = leaves(config);
        var root = config.getRoot();
        this.defaults = root == null || root.getDefaults() == null ? Map.of() : leaves(root.getDefaults());
        this.current = started;
        register(CONFIG, yaml -> new Change(() -> {
            reloadConfig.run();
            current = leaves(yaml);
        }, restartKeys(yaml)));
    }

    /**
     * config.yml의 일부 키를 다시 읽는다. 여기 적지 않은 키는 바뀌어도 반영되지 않으므로 운영자에게 재시작이 필요하다고 알린다.
     *
     * <p>준비 함수가 거절해도 그 키들이 지금 값 그대로면 넘어간다: 켤 때부터 잘못돼 그 기능만 기본값으로 도는 줄 하나 때문에 다른 값까지 못
     * 바꾸는 일을 막는다.
     *
     * @param keys 이 준비 함수가 반영하는 키 (예: {@code melee}는 {@code melee.*} 전체)
     */
    public void registerKeys(Part part, String... keys) {
        var own = List.of(keys);
        register(CONFIG, yaml -> {
            try {
                return part.prepare(yaml);
            } catch (Exception | LinkageError error) {
                if (only(own, leaves(yaml)).equals(only(own, current))) {
                    return Change.of(() -> { });
                }
                throw error;
            }
        });
        liveKeys.addAll(own);
    }

    /** 위치 참조({@code ref:})를 푸는 config.yml 키: locations.yml을 다시 읽으면 config.yml도 다시 읽는다. */
    public void registerLocatedKeys(Part part, String... keys) {
        // 값이 그대로여도 locations.yml 쪽이 틀렸을 수 있으므로 거절을 넘기지 않는다.
        register(CONFIG, part);
        liveKeys.addAll(List.of(keys));
        entries.get(CONFIG).locations = true;
    }

    /** {@link #registerKeys(Part, String...)}와 같되 키 목록을 상수로 들고 있는 곳에서 쓴다. */
    public void registerKeys(Part part, Collection<String> keys) {
        registerKeys(part, keys.toArray(String[]::new));
    }

    /** 쓰는 순간마다 {@code plugin.getConfig()}에서 읽는 키: 파일만 다시 읽으면 반영된다. */
    public void readOnUse(String... keys) {
        liveKeys.addAll(List.of(keys));
    }

    /**
     * 잘못된 항목만 건너뛰고 경고하는 설정: 전부터 있던 경고는 넘기고 새로 생긴 것만 거절한다. 켤 때부터 있던 문제 하나 때문에 같은
     * 파일의 다른 값까지 못 바꾸는 일을 막는다.
     */
    public static void rejectNew(String what, Collection<String> known, Collection<String> now) {
        var added = now.stream().filter(warning -> !known.contains(warning)).toList();
        if (!added.isEmpty()) {
            throw new IllegalArgumentException(what + ": " + String.join("; ", added));
        }
    }

    /**
     * 켤 때와 값이 다른데 다시 읽기로는 반영되지 않는 키. 비밀번호가 섞일 수 있어 값은 넣지 않는다. 파일에 없는 키는 기본값으로 비교한다:
     * 기본값과 같은 값을 새로 적거나 그런 줄을 지운 것은 바뀐 것이 아니다.
     */
    private List<String> restartKeys(ConfigurationSection yaml) {
        var now = leaves(yaml);
        var keys = new TreeSet<>(started.keySet());
        keys.addAll(now.keySet());
        return keys.stream().filter(key -> !Objects.equals(effective(started, key), effective(now, key)))
                .filter(key -> !within(liveKeys, key))
                .map(key -> "config.yml " + key).toList();
    }

    private String effective(Map<String, String> values, String key) {
        return values.getOrDefault(key, defaults.get(key));
    }

    private static boolean within(Collection<String> parents, String key) {
        return parents.stream().anyMatch(parent -> key.equals(parent) || key.startsWith(parent + "."));
    }

    private static Map<String, String> only(Collection<String> parents, Map<String, String> values) {
        var result = new LinkedHashMap<>(values);
        result.keySet().removeIf(key -> !within(parents, key));
        return result;
    }

    private static Map<String, String> leaves(ConfigurationSection config) {
        var values = new LinkedHashMap<String, String>();
        for (var key : config.getKeys(true)) {
            if (!config.isConfigurationSection(key)) {
                values.put(key, String.valueOf(config.get(key)));
            }
        }
        return values;
    }

    /** @param name 파일 이름에서 {@code .yml}을 뺀 것. 한 파일을 여러 기능이 쓰면 여러 번 등록한다. */
    public void register(String name, Part part) {
        entries.computeIfAbsent(name, key -> new Entry()).parts.add(Objects.requireNonNull(part));
    }

    /** {@code ref:}나 섬 이름을 푸는 파일: locations.yml이 바뀌면 이 파일도 다시 읽어야 새 위치를 쓴다. */
    public void registerLocated(String name, Part part) {
        register(name, part);
        entries.get(name).locations = true;
    }

    public List<String> names() {
        return List.copyOf(entries.keySet());
    }

    /** locations.yml을 다시 읽은 뒤 함께 다시 읽을 파일. */
    public List<String> locatedNames() {
        return entries.entrySet().stream().filter(entry -> entry.getValue().locations).map(Map.Entry::getKey).toList();
    }

    public Result reload(String name) {
        var entry = entries.get(name);
        if (entry == null) {
            return new Result(name, "이 설정을 쓰는 기능이 꺼져 있습니다", List.of());
        }
        var changes = new ArrayList<Change>();
        try {
            var yaml = reader.read(name);
            for (var part : List.copyOf(entry.parts)) {
                changes.add(part.prepare(yaml));
            }
        } catch (Exception | LinkageError error) {
            return new Result(name, reason(error), List.of());
        }
        var restart = new ArrayList<String>();
        for (var change : changes) {
            change.apply().run();
            restart.addAll(change.restart());
        }
        return new Result(name, null, restart.stream().distinct().toList());
    }

    /** 원인까지 이어 붙인다 (YAML 문법 오류는 줄 번호가 원인 쪽에 있다). */
    static String reason(Throwable error) {
        var text = new StringBuilder();
        String last = null;
        for (var at = error; at != null; at = at.getCause()) {
            var message = at.getMessage() == null ? at.getClass().getSimpleName() : at.getMessage();
            if (last == null || !last.contains(message)) {
                text.append(text.isEmpty() ? "" : " - ").append(message);
            }
            last = message;
        }
        return text.toString();
    }
}
