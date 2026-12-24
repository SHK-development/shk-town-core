package kr.shkworld.shktown.message;

import kr.shkworld.shktown.core.common.Won;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 플레이어에게 보내는 문구 (messages.yml, MiniMessage 형식). 서버 파일에 없는 키나 잘못된 파일은 JAR 기본값을 쓴다.
 * 자리표시자 값은 {@link Placeholder#unparsed}로 넣어 플레이어 이름·아이템 ID 같은 값이 태그로 해석되지 않는다.
 */
public final class Messages {
    public static final String FILE = "messages.yml";
    private static final MiniMessage MINI = MiniMessage.miniMessage();
    /** 천 단위 쉼표를 붙이지 않는 자리표시자: 좌표, 번호. */
    private static final Set<String> PLAIN_NUMBERS = Set.of("x", "y", "z", "id", "tx");

    /** {@link #reload}가 통째로 바꾼다 (부분 적용 없음). */
    private volatile Map<String, String> templates;
    /** 플레이어에게 {@link #send}나 {@link #tell}로 보낸 문구를 받는 곳 (폰 안내 창 PhoneToast). 어느 스레드에서나 불릴 수 있다. */
    private volatile BiConsumer<UUID, Component> sent = (player, message) -> { };
    private volatile BiConsumer<Player, Component> refused = (player, message) -> { };
    /** 유저 화면에 성공, 실패, 파괴 확률의 숫자를 보일까 (config.yml ui.show-chances). 판정과 기록에는 영향이 없다. */
    private volatile boolean chances;
    /** 안내를 열린 화면이 맡는가 (ScreenNotices). 맡으면 채팅에는 보내지 않는다. */
    private volatile BiPredicate<Player, Component> screen = (player, message) -> false;

    private Messages(Map<String, String> templates) {
        this.templates = Map.copyOf(templates);
    }

    /** 기동마다 JAR 기본 문구 전체를 적어 두는 참고용 파일 (읽지 않는다). */
    public static final String REFERENCE_FILE = "messages-default.yml";

    /**
     * 서버 파일이 없을 때 만드는 파일. 전체 기본 문구를 복사하면 운영자가 바꾼 값과 복사된 옛 기본값을 구분할 수 없어
     * 이후 JAR의 문구 수정이 모두 가려진다 (QA N4). 그래서 바꿀 키만 적는 빈 파일을 만든다.
     */
    static final String OVERRIDE_HEADER = """
            # SHK TOWN 문구 덮어쓰기 파일 (MiniMessage 형식)
            # 여기에 적은 키만 JAR 기본 문구 대신 쓰인다. 적지 않은 키는 플러그인을 올릴 때마다 새 기본 문구를 따른다.
            # 전체 기본 문구와 키 이름은 같은 폴더의 messages-default.yml을 참고한다 (기동마다 다시 쓰며, 그 파일은 읽지 않는다).
            # 예:
            # parttime:
            #   started: '<green><seat> 근무 시작'
            """;

    /** JAR 기본값 위에 서버 파일(plugins/SHKTown/messages.yml)을 덮는다. 서버 파일이 없으면 덮어쓰기용 빈 파일을 만든다. */
    public static Messages load(JavaPlugin plugin) {
        return load(plugin.getDataFolder().toPath(), plugin.getLogger());
    }

    static Messages load(java.nio.file.Path folder, Logger logger) {
        var merged = new HashMap<>(defaults().templates);
        try {
            Files.createDirectories(folder);
            writeReference(folder.resolve(REFERENCE_FILE), logger);
            merged = read(folder, logger, false);
        } catch (IOException | InvalidConfigurationException | RuntimeException error) {
            logger.log(Level.SEVERE, FILE + "을(를) 읽지 못해 기본 문구를 씁니다.", error);
        }
        return new Messages(merged);
    }

    /**
     * 실행 중에 서버 파일을 다시 읽는다 ({@code /shktown reload messages}). 파일을 읽지 못하거나 알 수 없는 키·잘못된 형식이
     * 하나라도 있으면 아무것도 바꾸지 않고 사유를 던진다 (부분 적용 없음).
     */
    public void reload(JavaPlugin plugin) throws IOException, InvalidConfigurationException {
        templates = Map.copyOf(read(plugin.getDataFolder().toPath(), plugin.getLogger(), true));
    }

    /** JAR 기본값 위에 서버 파일을 덮은 결과. strict면 문제가 있는 키가 하나라도 있을 때 IllegalArgumentException. */
    private static HashMap<String, String> read(java.nio.file.Path folder, Logger logger, boolean strict)
            throws IOException, InvalidConfigurationException {
        var merged = new HashMap<>(defaults().templates);
        var path = folder.resolve(FILE);
        if (Files.notExists(path)) {
            Files.writeString(path, OVERRIDE_HEADER, StandardCharsets.UTF_8);
        }
        var yaml = new YamlConfiguration();
        yaml.load(path.toFile());
        var problems = new java.util.ArrayList<String>();
        for (var entry : flatten(yaml).entrySet()) {
            if (!merged.containsKey(entry.getKey())) {
                problems.add("알 수 없는 키 " + entry.getKey());
                if (!strict) {
                    logger.warning(FILE + "의 알 수 없는 키를 무시합니다: " + entry.getKey());
                }
                continue;
            }
            if (!valid(entry.getValue(), strict ? null : logger, entry.getKey())) {
                problems.add(entry.getKey() + " 형식 오류");
                continue;
            }
            merged.put(entry.getKey(), entry.getValue());
        }
        if (strict && !problems.isEmpty()) {
            throw new IllegalArgumentException(String.join(", ", problems));
        }
        return merged;
    }

    /** 참고용 전체 기본 문구. 실패해도 문구 적용에는 영향이 없다. */
    private static void writeReference(java.nio.file.Path path, Logger logger) {
        try (InputStream in = Objects.requireNonNull(Messages.class.getClassLoader().getResourceAsStream(FILE))) {
            Files.write(path, ("# 참고용: JAR 기본 문구 전체. 이 파일은 기동마다 다시 쓰고 읽지 않는다. 바꿀 키는 messages.yml에 적는다.\n")
                    .getBytes(StandardCharsets.UTF_8));
            Files.write(path, in.readAllBytes(), java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException | RuntimeException error) {
            logger.warning(REFERENCE_FILE + "을(를) 쓰지 못했습니다: " + error.getMessage());
        }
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
            if (logger != null) {
                logger.warning(FILE + "의 " + key + " 형식이 잘못되어 기본 문구를 씁니다: " + error.getMessage());
            }
            return false;
        }
    }

    /** {@link #send}로 플레이어에게 보낸 문구를 받을 곳을 정한다 (하나만). */
    public void onSent(BiConsumer<UUID, Component> listener) {
        sent = Objects.requireNonNull(listener);
    }

    /**
     * 받는 사람이 한 일의 결과나 거절. 안내를 보여 주는 화면이 열려 있으면 그 화면에만 보이고 채팅에는 남기지 않는다. 화면이 없으면 채팅이다.
     * 본인이 한 일의 결과가 아니거나 채팅에 남아야 하는 것은 {@link #tell}로 보낸다.
     */
    public void send(CommandSender to, String key, Object... placeholders) {
        show(to, get(key, placeholders));
    }

    /**
     * 화면이 열려 있어도 채팅에 남기는 안내: 다른 사람이나 서버가 보낸 것, 여러 줄 목록, 채팅에 입력하라는 안내, 나중에 문의할 때 필요한
     * 결제 보류와 기록 실패. 열린 화면에도 함께 보인다.
     */
    public void tell(CommandSender to, String key, Object... placeholders) {
        tell(to, get(key, placeholders));
    }

    /** 이미 만든 안내를 {@link #tell(CommandSender, String, Object...)}처럼 보낸다. */
    public void tell(CommandSender to, Component message) {
        to.sendMessage(message);
        if (to instanceof Player player) {
            sent.accept(player.getUniqueId(), message);
        }
    }

    /**
     * 끝나지 않은 결제의 안내(보류, 기록 실패). {@link #tell}처럼 채팅에 남기고, 채팅에는 운영진이 거래를 찾을 번호를 붙인다. 화면에는 자리가
     * 좁아 번호를 빼고 보인다.
     *
     * @param transaction 거래 번호. 모르면 null
     */
    public void tellPayment(Player to, Object transaction, String key, Object... placeholders) {
        tellPayment(to, transaction, get(key, placeholders));
    }

    /** 이미 만든 안내를 {@link #tellPayment(Player, Object, String, Object...)}처럼 보낸다. */
    public void tellPayment(Player to, Object transaction, Component message) {
        to.sendMessage(transaction == null ? message
                : Component.textOfChildren(message, Component.space(), get("common.transaction", "tx", transaction)));
        sent.accept(to.getUniqueId(), message);
    }

    public void showChances(boolean show) {
        chances = show;
    }

    public boolean showsChances() {
        return chances;
    }

    /** {@link #refused}로 보낸 문구를 받을 곳을 정한다 (하나만). */
    public void onRefused(BiConsumer<Player, Component> listener) {
        refused = Objects.requireNonNull(listener);
    }

    /** 창 안에서 아이템을 옮기지 못하게 막은 이유. 액션바는 창에 가려지므로 열린 창 안에도 보여 준다. 메인 스레드. */
    public void refused(Player to, String key) {
        var message = get(key);
        to.sendActionBar(message);
        refused.accept(to, message);
    }

    /** 열린 화면이 안내를 맡을지 정하는 곳. true면 그쪽이 화면에 보이거나, 보일 수 없게 되면 채팅으로 보낸다. */
    public void onScreen(BiPredicate<Player, Component> taking) {
        screen = Objects.requireNonNull(taking);
    }

    /** 이미 만든 안내를 {@link #send}처럼 보낸다. */
    public void show(CommandSender to, Component message) {
        if (!(to instanceof Player player)) {
            to.sendMessage(message);
            return;
        }
        if (!screen.test(player, message)) {
            player.sendMessage(message);
        }
        sent.accept(player.getUniqueId(), message);
    }

    /** {@link #show(CommandSender, Component)}와 같다. 태그가 없는 글자 그대로 보낸다. */
    public void show(CommandSender to, String text) {
        show(to, Component.text(text));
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
                    : Placeholder.unparsed(name, text(name, value));
        }
        return MINI.deserialize(template, resolvers);
    }

    /** 숫자로 넘긴 값에는 천 단위 쉼표를 붙인다. 좌표와 번호는 그대로 둔다. */
    private static String text(String name, Object value) {
        if (PLAIN_NUMBERS.contains(name)) {
            return String.valueOf(value);
        }
        return switch (value) {
            case Integer number -> Won.format(number);
            case Long number -> Won.format(number);
            case BigDecimal number -> new DecimalFormat("#,##0.##", DecimalFormatSymbols.getInstance(Locale.ROOT)).format(number);
            case null, default -> String.valueOf(value);
        };
    }
}
