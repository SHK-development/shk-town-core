package kr.shkworld.shktown.bootstrap;

import kr.shkworld.shktown.command.settings.SettingsMenu;
import kr.shkworld.shktown.listener.onboarding.FirstJoinWelcome;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.PlayerSettingsStorage;
import kr.shkworld.shktown.service.alpha.PlayEvents;
import kr.shkworld.shktown.service.settings.PlayerFont;
import kr.shkworld.shktown.service.settings.PlayerPreferences;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.SQLException;
import java.util.logging.Level;

/**
 * 플레이어 설정 연결: /설정 메뉴, UI 글꼴, [임시] 첫 접속 환영 화면, HUD·BGM·효과음·힌트 개인 설정
 * ({@code SHKTown}에서 분리, T-CORE-020). 글꼴·개인 설정은 실패하면 그것만 끄고(null) 다른 기능은 그대로 시작한다.
 *
 * @param menu        /설정 메뉴 (항상 있음)
 * @param font        UI 글꼴, 켜지 못했으면 null
 * @param preferences 개인 설정, 켜지 못했으면 null (호출자가 기본값으로 동작)
 */
public record PlayerSettingsBootstrap(SettingsMenu menu, PlayerFont font, PlayerPreferences preferences) {

    public static PlayerSettingsBootstrap start(JavaPlugin plugin, DataSource database, Messages messages,
                                                PlayEvents events) {
        var settingsMenu = new SettingsMenu(plugin, messages);
        settingsMenu.enable();
        var font = font(plugin, database, messages, events, settingsMenu);
        welcome(plugin);
        var preferences = preferences(plugin, database, messages, settingsMenu);
        return new PlayerSettingsBootstrap(settingsMenu, font, preferences);
    }

    /** 플레이어별 UI 글꼴 (player_settings 키 ui.font). 실패하면 null. */
    private static PlayerFont font(JavaPlugin plugin, DataSource database, Messages messages, PlayEvents events,
                                   SettingsMenu settingsMenu) {
        try {
            var fontSettings = new PlayerSettingsStorage();
            fontSettings.initialize(database);
            var playerFont = PlayerFont.create(plugin, new PlayerTasks(plugin, database), fontSettings, messages,
                    plugin.getConfig().getConfigurationSection("ui"));
            playerFont.enable(settingsMenu);
            playerFont.playEvents(events);
            // /설정을 Glyphwork 설정 화면으로 연다 (ui.settings-menu 기본 이름, 비우면 상자 메뉴). 상자 메뉴는 /설정 상자.
            var settingsBase = plugin.getConfig().getString("ui.settings-menu", "").trim();
            if (!settingsBase.isEmpty()) {
                settingsMenu.externalMenu(player -> plugin.getServer().dispatchCommand(plugin.getServer().getConsoleSender(),
                        "shkui open " + settingsBase + " " + player.getName()));
                playerFont.onSaveFailed(player -> plugin.getServer().dispatchCommand(plugin.getServer().getConsoleSender(),
                        "shkui open " + settingsBase + " " + player.getName()));
            }
            return playerFont;
        } catch (IOException | SQLException | RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "플레이어 글꼴 설정을 켜지 못했습니다 (config.yml ui 확인).", e);
            return null;
        }
    }

    /** [임시] 첫 접속 환영 화면 (ui.welcome-menu, 기본 꺼짐). */
    private static void welcome(JavaPlugin plugin) {
        FirstJoinWelcome.Settings.parse(plugin.getConfig().getConfigurationSection("ui"),
                        warning -> plugin.getLogger().warning(warning))
                .ifPresent(welcome -> plugin.getServer().getPluginManager().registerEvents(
                        new FirstJoinWelcome(plugin, welcome), plugin));
    }

    /** 플레이어별 HUD·BGM·효과음·힌트 설정 (player_settings 키 ui.hud 등). 실패하면 null. */
    private static PlayerPreferences preferences(JavaPlugin plugin, DataSource database, Messages messages,
                                                 SettingsMenu settingsMenu) {
        try {
            var preferenceStorage = new PlayerSettingsStorage();
            preferenceStorage.initialize(database);
            var playerPreferences = PlayerPreferences.create(plugin, new PlayerTasks(plugin, database), preferenceStorage,
                    messages, plugin.getConfig().getConfigurationSection("ui"));
            playerPreferences.enable(settingsMenu);
            var settingsScreen = plugin.getConfig().getString("ui.settings-menu", "").trim();
            if (!settingsScreen.isEmpty()) {
                playerPreferences.onSaveFailed(player -> plugin.getServer().dispatchCommand(plugin.getServer().getConsoleSender(),
                        "shkui open " + settingsScreen + " " + player.getName()));
            }
            return playerPreferences;
        } catch (IOException | SQLException | RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "플레이어 개인 설정(HUD·BGM·효과음·힌트)을 켜지 못했습니다.", e);
            return null;
        }
    }
}
