package kr.shkworld.shktown.service.settings;

import kr.shkworld.shktown.command.settings.SettingsMenu;
import kr.shkworld.shktown.core.common.Preference;
import kr.shkworld.shktown.core.common.Preferences;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.PlayerSettingsStorage;
import kr.shkworld.shktown.task.PlayerTasks;
import net.kyori.adventure.text.Component;
import org.bukkit.SoundCategory;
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
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;

/**
 * 켜짐/꺼짐 개인 설정 {@link Preference} (HUD·BGM·효과음·상호작용 힌트)의 저장·캐시·{@code /설정} 메뉴 연결.
 * 값은 {@code player_settings}에 저장하고(재접속·재시작 뒤에도 유지) 읽는 쪽은 {@link #enabled}로 메모리만 본다.
 * 저장에 성공한 뒤에만 캐시와 부수 동작(BGM 정지, HUD 훅, 변경 알림)을 반영한다. 값을 못 불러오면 기본값(켜짐)으로 남는다.
 * <p>
 * 실제 사용처: 직업 경험치 HUD·BGM 정지·효과음·힌트는 각 기능이 {@link Preferences}로 확인한다.
 * 외부 플러그인이 직접 재생하는 소리와 BetterHud 상시 HUD는 Core가 막을 수 없으므로 {@code ui.hud-hooks} 콘솔 명령 훅과
 * {@code %shktown_setting_<이름>%}으로 연결한다.
 */
public final class PlayerPreferences implements Preferences, Listener {
    private final JavaPlugin plugin;
    private final PlayerTasks tasks;
    private final PlayerSettingsStorage storage;
    private final Messages messages;
    private final Clock clock;
    /** HUD가 꺼질 때/켜질 때 콘솔로 실행할 명령 ({player} 치환). 비어 있으면 실행하지 않는다. */
    private volatile List<String> hudOff;
    private volatile List<String> hudOn;
    private final Map<UUID, Map<Preference, Boolean>> cache = new ConcurrentHashMap<>();
    private final List<BiConsumer<Player, Preference>> listeners = new CopyOnWriteArrayList<>();

    PlayerPreferences(JavaPlugin plugin, PlayerTasks tasks, PlayerSettingsStorage storage, Messages messages, Clock clock,
                      List<String> hudOff, List<String> hudOn) {
        this.plugin = plugin;
        this.tasks = tasks;
        this.storage = storage;
        this.messages = messages;
        this.clock = clock;
        this.hudOff = List.copyOf(hudOff);
        this.hudOn = List.copyOf(hudOn);
    }

    /** {@code config.yml}의 {@code ui.hud-hooks.show/hide}를 읽는다. */
    public static PlayerPreferences create(JavaPlugin plugin, PlayerTasks tasks, PlayerSettingsStorage storage,
                                           Messages messages, ConfigurationSection ui) {
        return new PlayerPreferences(plugin, tasks, storage, messages, Clock.systemUTC(), hudHook(ui, "hide"),
                hudHook(ui, "show"));
    }

    private static List<String> hudHook(ConfigurationSection ui, String name) {
        return ui == null ? List.of() : List.copyOf(ui.getStringList("hud-hooks." + name));
    }

    /** 다시 읽기(/shktown reload config). 다음에 HUD를 켜고 끌 때부터 새 명령을 쓴다. */
    public void reload(ConfigurationSection ui) {
        hudOff = hudHook(ui, "hide");
        hudOn = hudHook(ui, "show");
    }

    @Override
    public boolean enabled(UUID player, Preference preference) {
        var values = cache.get(player);
        var value = values == null ? null : values.get(preference);
        return value == null ? preference.defaultOn() : value;
    }

    /** 값이 바뀐 직후(저장 성공 뒤, 메인 스레드)에 알려 받는다. 예: HUD 팝업 즉시 숨김. */
    public void onChange(BiConsumer<Player, Preference> listener) {
        listeners.add(listener);
    }

    /** 저장 실패 후 할 일 (설정 화면 다시 열기: 화면의 임시 토글 값을 실제 값으로 되돌린다). */
    private volatile java.util.function.Consumer<Player> saveFailed = player -> {};

    public void onSaveFailed(java.util.function.Consumer<Player> action) {
        saveFailed = action;
    }

    public void enable(SettingsMenu settingsMenu) {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        for (var player : plugin.getServer().getOnlinePlayers()) {
            load(player);
        }
        if (settingsMenu == null) {
            return;
        }
        for (var preference : Preference.values()) {
            settingsMenu.register(new SettingsMenu.Toggle() {
                @Override
                public String id() {
                    return preference.key();
                }

                @Override
                public Component title() {
                    return messages.get("prefs." + preference.placeholder() + ".title");
                }

                @Override
                public Component description() {
                    return messages.get("prefs." + preference.placeholder() + ".desc");
                }

                @Override
                public boolean enabled(Player player) {
                    return PlayerPreferences.this.enabled(player.getUniqueId(), preference);
                }

                @Override
                public void set(Player player, boolean on, Runnable done) {
                    change(player, preference, on, done);
                }
            });
        }
    }

    /** {@code %shktown_setting_<이름>%}: true/false. 모르는 이름이면 빈 값. */
    public String placeholder(UUID player, String name) {
        return Preference.byPlaceholder(name).map(p -> String.valueOf(enabled(player, p))).orElse("");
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
        tasks.run(id, connection -> {
            var stored = new EnumMap<Preference, Boolean>(Preference.class);
            for (var preference : Preference.values()) {
                var value = storage.find(connection, id, preference.key());
                value.ifPresent(v -> stored.put(preference, preference.parse(v)));
            }
            return stored;
        }, stored -> {
            if (!stored.isEmpty()) {
                cache.put(id, new ConcurrentHashMap<>(stored));
            }
            var online = plugin.getServer().getPlayer(id);
            // BetterHud는 접속할 때 기본 HUD를 다시 붙인다. 꺼 둔 플레이어는 그 뒤에 다시 숨긴다.
            if (online != null && Boolean.FALSE.equals(stored.get(Preference.HUD))) {
                plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
                    var again = plugin.getServer().getPlayer(id);
                    if (again != null && !enabled(id, Preference.HUD)) {
                        runHooks(again, hudOff);
                    }
                }, 40L);
            }
        }, () -> plugin.getLogger().warning("개인 설정을 불러오지 못해 기본값을 씁니다: " + player.getName()));
    }

    // ---------- 변경 ----------

    /** 저장에 성공했을 때만 캐시·부수 동작·{@code done}을 반영한다 (메인 스레드). 실패하면 이전 값이 유지된다. */
    public void change(Player player, Preference preference, boolean on, Runnable done) {
        var id = player.getUniqueId();
        long now = clock.millis();
        tasks.run(id, connection -> {
            storage.save(connection, id, preference.key(), String.valueOf(on), now);
            return on;
        }, saved -> {
            cache.computeIfAbsent(id, key -> new ConcurrentHashMap<>()).put(preference, saved);
            var online = plugin.getServer().getPlayer(id);
            if (online != null) {
                apply(online, preference, saved);
                messages.result(online, saved ? "prefs.turned-on" : "prefs.turned-off",
                        "name", messages.get("prefs." + preference.placeholder() + ".title"));
            }
            done.run();
        }, () -> {
            var online = plugin.getServer().getPlayer(id);
            if (online != null) {
                messages.result(online, "prefs.save-failed");
                saveFailed.accept(online);
            }
        });
    }

    private void apply(Player player, Preference preference, boolean on) {
        if (preference == Preference.BGM && !on) {
            // 서버가 재생한 배경음악만 멈춘다. 클라이언트가 스스로 재생하는 바닐라 배경음악은 서버가 멈출 수 없다.
            player.stopSound(SoundCategory.MUSIC);
        }
        if (preference == Preference.HUD) {
            runHooks(player, on ? hudOn : hudOff);
        }
        for (var listener : listeners) {
            try {
                listener.accept(player, preference);
            } catch (RuntimeException error) {
                plugin.getLogger().warning("개인 설정 변경 알림 처리에 실패했습니다: " + error.getMessage());
            }
        }
    }

    private void runHooks(Player player, List<String> templates) {
        for (var template : new ArrayList<>(templates)) {
            var command = template.replace("{player}", player.getName());
            try {
                plugin.getServer().dispatchCommand(plugin.getServer().getConsoleSender(), command);
            } catch (RuntimeException error) {
                plugin.getLogger().warning("HUD 훅 명령을 실행하지 못했습니다: " + command + " (" + error.getMessage() + ")");
            }
        }
    }
}
