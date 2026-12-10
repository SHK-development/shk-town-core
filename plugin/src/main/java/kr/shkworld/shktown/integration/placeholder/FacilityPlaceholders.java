package kr.shkworld.shktown.integration.placeholder;

import kr.shkworld.shktown.service.facility.FacilityStatus;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** {@code %shkfacility_…%}: 편의시설 메뉴용 읽기 전용 값. 키 목록은 {@link FacilityStatus}를 본다. */
public final class FacilityPlaceholders extends PlaceholderExpansion implements Listener {
    private final JavaPlugin plugin;
    private final FacilityStatus status;

    public FacilityPlaceholders(JavaPlugin plugin, FacilityStatus status) {
        this.plugin = plugin;
        this.status = status;
    }

    public void enable() {
        register();
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    @Override
    public String getIdentifier() {
        return "shkfacility";
    }

    @Override
    public String getAuthor() {
        return String.join(", ", plugin.getPluginMeta().getAuthors());
    }

    @Override
    public String getVersion() {
        return plugin.getPluginMeta().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public String onRequest(OfflinePlayer player, String params) {
        return player == null ? "" : status.value(player.getUniqueId(), params);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        status.forget(event.getPlayer().getUniqueId());
    }
}
