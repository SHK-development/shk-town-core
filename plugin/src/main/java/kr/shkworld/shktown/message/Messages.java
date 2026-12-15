package kr.shkworld.shktown.message;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 플레이어에게 보내는 문구 (messages.yml, MiniMessage 형식). 서버 파일에 없는 키나 잘못된 파일은 JAR 기본값을 쓴다.
 * 자리표시자 값은 {@link Placeholder#unparsed}로 넣어 플레이어 이름·아이템 ID 같은 값이 태그로 해석되지 않는다.
 */
public final class Messages {
    public static final String FILE = "messages.yml";
    private static final MiniMessage MINI = MiniMessage.miniMessage();

    private final Map<String, String> templates;

    private Messages(Map<String, String> templates) {
        this.templates = Map.copyOf(templates);
    }

    /** JAR 기본값 위에 서버 파일(plugins/SHKTown/messages.yml)을 덮는다. 서버 파일이 없으면 기본 파일을 만든다. */
    public static Messages load(JavaPlugin plugin) {
        var logger = plugin.getLogger();
        var merged = new HashMap<>(defaults().templates);
        var path = plugin.getDataFolder().toPath().resolve(FILE);
        try {
            if (Files.notExists(path)) {
                plugin.saveResource(FILE, false);
            }
            var yaml = new YamlConfiguration();
            yaml.load(path.toFile());
            for (var entry : flatten(yaml).entrySet()) {
                if (!merged.containsKey(entry.getKey())) {
                    logger.warning(FILE + "의 알 수 없는 키를 무시합니다: " + entry.getKey());
                    continue;
                }
                if (!valid(entry.getValue(), logger, entry.getKey())) {
                    continue;
                }
                merged.put(entry.getKey(), entry.getValue());
            }
        } catch (IOException | InvalidConfigurationException | RuntimeException error) {
            logger.log(Level.SEVERE, FILE + "을(를) 읽지 못해 기본 문구를 씁니다.", error);
        }
        return new Messages(merged);
    }

    /** JAR에 들어 있는 기본 문구. */
    public static Messages defaults() {
        try (InputStream in = Objects.requireNonNull(Messages.class.getClassLoader().getResourceAsStream(FILE),
                "JAR에 " + FILE + "이 없습니다")) {
            var yaml = YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
            return new Messages(flatten(yaml));
        } catch (IOException error) {
            throw new IllegalStateException(FILE + " 기본값을 읽지 못했습니다", error);
        }
    }

    private static Map<String, String> flatten(YamlConfiguration yaml) {
        var result = new HashMap<String, String>();
        for (var key : yaml.getKeys(true)) {
            if (yaml.isString(key)) {
                result.put(key, yaml.getString(key));
            }
        }
        return result;
    }

    private static boolean valid(String template, Logger logger, String key) {
        try {
            MINI.deserialize(template);
            return true;
        } catch (RuntimeException error) {
            logger.warning(FILE + "의 " + key + " 형식이 잘못되어 기본 문구를 씁니다: " + error.getMessage());
            return false;
        }
    }

    public Set<String> keys() {
        return Collections.unmodifiableSet(templates.keySet());
    }

    /**
     * @param placeholders 이름과 값의 쌍 ({@code "job", "벌목", "grade", 3}). 문구에서는 {@code <job>}으로 쓴다.
     */
    public Component get(String key, Object... placeholders) {
        var template = templates.get(key);
        if (template == null) {
            // 키 누락은 MessagesTest가 막는다. 실행 중에는 키 이름을 그대로 보여 준다.
            return Component.text(key);
        }
        if (placeholders.length % 2 != 0) {
            throw new IllegalArgumentException("자리표시자는 이름과 값의 쌍이어야 합니다: " + key);
        }
        var resolvers = new TagResolver[placeholders.length / 2];
        for (int i = 0; i < resolvers.length; i++) {
            var name = (String) placeholders[2 * i];
            var value = placeholders[2 * i + 1];
            // Component를 문자열로 바꾸면 TextComponentImpl{...}가 그대로 보인다 (CORE-12). 문구 조각은 그대로 끼운다.
            resolvers[i] = value instanceof net.kyori.adventure.text.ComponentLike component
                    ? Placeholder.component(name, component)
                    : Placeholder.unparsed(name, String.valueOf(value));
        }
        return MINI.deserialize(template, resolvers);
    }
}
