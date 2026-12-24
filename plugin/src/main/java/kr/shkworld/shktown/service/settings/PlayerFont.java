package kr.shkworld.shktown.service.settings;

import kr.shkworld.shktown.command.settings.SettingsMenu;
import kr.shkworld.shktown.core.common.FontChoices;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.PlayerSettingsStorage;
import kr.shkworld.shktown.service.alpha.PlayEvents;
import kr.shkworld.shktown.task.PlayerTasks;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 플레이어별 UI 글꼴 설정 (기존 {@code player_settings}의 {@value #KEY} 키). 글꼴 자체의 적용(리소스 팩·메뉴)은 UI 쪽이 맡고,
 * Core는 저장·조회·변경 창구만 둔다.
 * <ul>
 *   <li>조회: {@link #font(UUID)} ({@code %shktown_ui_font%}), 콘솔 {@code /shkui open <기본이름> <플레이어>}</li>
 *   <li>변경: {@code /글꼴 [글꼴]}, {@code /설정} 메뉴 (글꼴이 2종일 때). 저장에 성공한 뒤에만 캐시와 훅({@code ui.font-hooks})을 반영한다</li>
 * </ul>
 * 저장된 값을 불러오기 전(접속 직후)에는 기본 글꼴을 돌려준다. 값을 못 불러오면 기본 글꼴로 남고 거래·게임에는 영향이 없다.
 */
public final class PlayerFont implements Listener, TabExecutor {
    public static final String KEY = "ui.font";

    private final JavaPlugin plugin;
    private final PlayerTasks tasks;
    private final PlayerSettingsStorage storage;
    private final Messages messages;
    private final Clock clock;
    private volatile Rules rules;
    private SettingsMenu settingsMenu;
    private final Map<UUID, String> cache = new ConcurrentHashMap<>();

    PlayerFont(JavaPlugin plugin, PlayerTasks tasks, PlayerSettingsStorage storage, Messages messages, Clock clock,
               Rules rules) {
        this.plugin = plugin;
        this.tasks = tasks;
        this.storage = storage;
        this.messages = messages;
        this.clock = clock;
        this.rules = rules;
    }

    /** {@code config.yml}의 {@code ui} 구역을 읽는다. 설정 오류는 예외로 알려 호출자가 이 기능만 끈다. */
    public static PlayerFont create(JavaPlugin plugin, PlayerTasks tasks, PlayerSettingsStorage storage,
                                    Messages messages, ConfigurationSection ui) {
        return new PlayerFont(plugin, tasks, storage, messages, Clock.systemUTC(), Rules.read(ui));
    }

    /**
     * {@code ui}의 글꼴·메뉴 설정.
     *
     * @param hooks 글꼴 ID → 변경에 성공했을 때 콘솔로 실행할 명령 ({player}, {font} 치환)
     */
    public record Rules(FontChoices choices, Map<String, List<String>> hooks, String menuCommand, boolean hooksOnJoin) {
        private static final List<String> MENU_KEYS = List.of("ui.settings-menu", "ui.license-menu", "ui.phone-menu",
                "ui.transfer-menu", "ui.welcome-menu");

        /** 잘못된 값은 예외로 알린다. */
        public static Rules read(ConfigurationSection ui) {
            var fonts = ui == null || !ui.contains("fonts") ? List.of("vanilla", "galmuri") : ui.getStringList("fonts");
            var defaultFont = ui == null ? "vanilla" : ui.getString("default-font", fonts.isEmpty() ? "vanilla" : fonts.getFirst());
            var choices = new FontChoices(fonts, defaultFont);
            var hooks = new java.util.LinkedHashMap<String, List<String>>();
            var hookSection = ui == null ? null : ui.getConfigurationSection("font-hooks");
            if (hookSection != null) {
                for (var font : hookSection.getKeys(false)) {
                    if (choices.valid(font)) { // 지금 쓰지 않는 글꼴의 명령은 남겨 둘 수 있다
                        hooks.put(font, List.copyOf(hookSection.getStringList(font)));
                    }
                }
            }
            var menuCommand = ui == null ? "glyphwork menu {menu} {player}"
                    : ui.getString("menu-command", "glyphwork menu {menu} {player}");
            return new Rules(choices, Map.copyOf(hooks), menuCommand, ui != null && ui.getBoolean("hooks-on-join", false));
        }

        /**
         * 설정에 적힌 메뉴 기본 이름 중 Glyphwork 메뉴 파일이 없는 것 (L4 D1 재발 방지: 없는 메뉴라 /라이센스가 안 열렸다).
         * 메뉴 명령이 Glyphwork가 아니거나 Glyphwork 메뉴 폴더가 없으면 확인하지 않는다.
         */
        public List<String> menuProblems(JavaPlugin plugin, ConfigurationSection config) {
            var menus = plugin.getDataFolder().toPath().resolveSibling("Glyphwork").resolve("menus");
            if (!menuCommand.startsWith("glyphwork ") || !java.nio.file.Files.isDirectory(menus)) {
                return List.of();
            }
            var problems = new ArrayList<String>();
            for (var key : MENU_KEYS) {
                var base = config.getString(key, "").trim();
                var missing = base.isEmpty() ? List.<String>of() : missingMenuFiles(menus, choices, base);
                if (!missing.isEmpty()) {
                    problems.add(key + " '" + base + "': Glyphwork 메뉴가 없습니다 " + missing
                            + " (plugins/Glyphwork/menus 확인). 이 메뉴는 열리지 않습니다.");
                }
            }
            return problems;
        }
    }

    /** 다시 읽기(/shktown reload config). 목록에서 빠진 글꼴을 고른 플레이어는 기본 글꼴로 보이고, 다음 접속 때 저장값도 기본 글꼴이 된다. */
    public void reload(Rules rules) {
        this.rules = rules;
        syncToggle();
    }

    /** 글꼴별 메뉴 이름 중 {@code <menus>/<이름>.yml}이 없는 것. 메뉴 이름 형식이 아니면 기본 이름 하나를 돌려준다. */
    static List<String> missingMenuFiles(java.nio.file.Path menus, FontChoices choices, String base) {
        var names = choices.menuNames(base);
        if (names.isEmpty()) {
            return List.of(base);
        }
        return names.stream().filter(name -> !java.nio.file.Files.isRegularFile(menus.resolve(name + ".yml"))).toList();
    }

    /** 현재 글꼴 ID. 메인 스레드·PlaceholderAPI 어디서든 메모리만 읽는다. */
    public String font(UUID player) {
        return rules.choices().resolve(cache.get(player));
    }

    /** 저장 실패 후 할 일 (설정 화면 다시 열기: 화면의 임시 토글 값을 실제 값으로 되돌린다). */
    private volatile java.util.function.Consumer<Player> saveFailed = player -> {};

    public void onSaveFailed(java.util.function.Consumer<Player> action) {
        saveFailed = action;
    }

    /** 알파 데이터: 글꼴 메뉴({@code /shkui open})로 연 Glyphwork 메뉴를 기록한다 (alpha-data.md ADATA-REQ-003). */
    private volatile PlayEvents events = PlayEvents.NONE;

    public void playEvents(PlayEvents events) {
        this.events = Objects.requireNonNull(events);
    }

    public void enable(SettingsMenu settingsMenu) {
        var command = Objects.requireNonNull(plugin.getCommand("글꼴"), "plugin.yml에 없는 명령: 글꼴");
        command.setExecutor(this);
        command.setTabCompleter(this);
        var open = Objects.requireNonNull(plugin.getCommand("shkui"), "plugin.yml에 없는 명령: shkui");
        open.setExecutor(this);
        open.setTabCompleter(this);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        for (var player : plugin.getServer().getOnlinePlayers()) {
            load(player);
        }
        this.settingsMenu = settingsMenu;
        syncToggle();
    }

    /** 켜고 끄는 항목은 글꼴이 2종일 때만 뜻이 있다. */
    private void syncToggle() {
        if (settingsMenu == null) {
            return;
        }
        if (rules.choices().fonts().size() != 2) {
            settingsMenu.unregister(KEY);
        } else {
            settingsMenu.register(new SettingsMenu.Toggle() {
                @Override
                public String id() {
                    return KEY;
                }

                @Override
                public Component title() {
                    return messages.get("ui-font.setting-title");
                }

                @Override
                public Component description() {
                    return messages.get("ui-font.setting-desc", "font", displayName(rules.choices().fonts().get(1)));
                }

                @Override
                public boolean enabled(Player player) {
                    return !font(player.getUniqueId()).equals(rules.choices().fonts().getFirst());
                }

                @Override
                public void set(Player player, boolean on, Runnable done) {
                    change(player, rules.choices().fonts().get(on ? 1 : 0), done);
                }
            });
        }
    }

    // ---------- 접속·퇴장 ----------

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        load(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        cache.remove(event.getPlayer().getUniqueId());
    }

    private void load(Player player) {
        var id = player.getUniqueId();
        tasks.run(id, connection -> storage.find(connection, id, KEY), value -> {
            var rules = this.rules;
            var font = rules.choices().resolve(value.orElse(null));
            value.ifPresent(v -> cache.put(id, v));
            var online = plugin.getServer().getPlayer(id);
            if (online == null) {
                return;
            }
            if (value.isPresent() && !rules.choices().valid(value.get())) {
                dropUnusedFont(online, font);
            } else if (rules.hooksOnJoin()) {
                runHooks(online, font);
            }
        }, () -> plugin.getLogger().warning("글꼴 설정을 불러오지 못해 기본 글꼴을 씁니다: " + player.getName()));
    }

    /** 더 쓰지 않는 글꼴을 골라 둔 사람을 기본 글꼴로 돌린다. 글꼴 팩을 한 번만 끄도록 저장값도 바꾼다. */
    private void dropUnusedFont(Player player, String font) {
        var id = player.getUniqueId();
        long now = clock.millis();
        tasks.run(id, connection -> {
            storage.save(connection, id, KEY, font, now);
            return font;
        }, saved -> {
            cache.put(id, saved);
            var online = plugin.getServer().getPlayer(id);
            if (online != null) {
                runHooks(online, saved);
            }
        }, () -> plugin.getLogger().warning("쓰지 않는 글꼴 설정을 기본 글꼴로 바꾸지 못했습니다: " + id));
    }

    // ---------- 변경 ----------

    /** 저장에 성공했을 때만 캐시·훅·{@code done}을 반영한다 (메인 스레드). 실패하면 이전 값이 유지된다. */
    public void change(Player player, String font, Runnable done) {
        if (!rules.choices().valid(font)) {
            return;
        }
        var id = player.getUniqueId();
        long now = clock.millis();
        tasks.run(id, connection -> {
            storage.save(connection, id, KEY, font, now);
            return font;
        }, saved -> {
            cache.put(id, saved);
            var online = plugin.getServer().getPlayer(id);
            if (online != null) {
                runHooks(online, saved);
                messages.result(online, "ui-font.changed", "font", displayName(saved));
            }
            done.run();
        }, () -> {
            var online = plugin.getServer().getPlayer(id);
            if (online != null) {
                messages.result(online, "ui-font.save-failed");
                saveFailed.accept(online);
            }
        });
    }

    private void runHooks(Player player, String font) {
        for (var template : rules.hooks().getOrDefault(font, List.of())) {
            var command = template.replace("{player}", player.getName()).replace("{font}", font);
            try {
                plugin.getServer().dispatchCommand(plugin.getServer().getConsoleSender(), command);
            } catch (RuntimeException error) {
                plugin.getLogger().warning("글꼴 훅 명령을 실행하지 못했습니다: " + command + " (" + error.getMessage() + ")");
            }
        }
    }

    // ---------- 명령 ----------

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equals("shkui")) {
            return openMenu(sender, args);
        }
        if (!(sender instanceof Player player)) {
            messages.send(sender, "common.player-only");
            return true;
        }
        if (args.length == 0 || rules.choices().fonts().size() == 1) {
            player.performCommand("설정"); // 글꼴은 설정 화면에서 고른다. 고를 글꼴이 하나면 바꿀 것도 없다
            return true;
        }
        var chosen = args.length == 1 ? fromInput(args[0]) : null;
        if (chosen == null) {
            messages.send(player, "ui-font.usage", "fonts", String.join("|", displayNames()));
            return true;
        }
        change(player, chosen, () -> { });
        return true;
    }

    /**
     * 플레이어에게 보이는 글꼴 이름 ({@code messages.yml}의 {@code ui-font.names.<ID>}, 예: 기본·갈무리).
     * 내부 ID(vanilla·galmuri)는 채팅에 내보내지 않는다. 이름이 정의되지 않은 글꼴만 ID를 그대로 쓴다.
     */
    Component displayName(String font) {
        var key = "ui-font.names." + font;
        return messages.keys().contains(key) ? messages.get(key) : Component.text(font);
    }

    private List<String> displayNames() {
        return rules.choices().fonts().stream().map(this::plainName).toList();
    }

    private String plainName(String font) {
        var out = new StringBuilder();
        appendText(displayName(font), out);
        return out.toString();
    }

    private static void appendText(Component component, StringBuilder out) {
        if (component instanceof net.kyori.adventure.text.TextComponent text) {
            out.append(text.content());
        }
        component.children().forEach(child -> appendText(child, out));
    }

    /** {@code /글꼴} 인자: 표시명(기본·갈무리) 또는 내부 ID. 둘 다 아니면 null. */
    String fromInput(String input) {
        var choices = rules.choices();
        if (choices.valid(input)) {
            return input;
        }
        for (var font : choices.fonts()) {
            if (plainName(font).equals(input)) {
                return font;
            }
        }
        return null;
    }

    /** 콘솔 {@code /shkui open <기본이름> <플레이어>}: 플레이어 글꼴에 맞는 메뉴 이름을 골라 {@code ui.menu-command}로 연다. */
    private boolean openMenu(CommandSender sender, String[] args) {
        if (args.length != 3 || !args[0].equalsIgnoreCase("open")) {
            return false;
        }
        var target = Bukkit.getPlayerExact(args[2]);
        if (target == null) {
            messages.send(sender, "ui-font.open-offline", "player", args[2]);
            return true;
        }
        var menu = rules.choices().menuName(args[1], font(target.getUniqueId()));
        if (menu == null) {
            messages.send(sender, "ui-font.open-bad-menu", "menu", args[1]);
            return true;
        }
        events.record(target, "gui_open", args[1]);
        var run = rules.menuCommand().replace("{menu}", menu).replace("{player}", target.getName());
        plugin.getServer().dispatchCommand(plugin.getServer().getConsoleSender(), run);
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        var result = new ArrayList<String>();
        if (command.getName().equals("shkui")) {
            if (args.length == 1) {
                result.add("open");
            } else if (args.length == 3) {
                plugin.getServer().getOnlinePlayers().forEach(p -> result.add(p.getName()));
            }
        } else if (args.length == 1) {
            result.addAll(displayNames());
        }
        return result.stream().filter(s -> args.length == 0 || s.startsWith(args[args.length - 1])).toList();
    }
}
