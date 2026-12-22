package kr.shkworld.shktown.config.transit;

import kr.shkworld.shktown.config.ServerYaml;
import kr.shkworld.shktown.config.location.Locations;
import kr.shkworld.shktown.core.transit.TransitConfig;
import kr.shkworld.shktown.core.transit.TransitMode;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.util.logging.Level;

/**
 * 현재 교통 설정 (transit.yml). 읽기에 실패하면 이전 설정을 그대로 두고 알린다. 파일이 없거나 비어도 서버는 뜬다
 * (노선·역이 없으면 이용할 곳이 없을 뿐이다).
 */
public final class TransitSettings {
    public static final String FILE = "transit.yml";

    private final JavaPlugin plugin;
    private final Locations locations;
    private volatile TransitConfig config = TransitConfig.empty();
    private Runnable reloaded = () -> {};

    public TransitSettings(JavaPlugin plugin, Locations locations) {
        this.plugin = plugin;
        this.locations = locations;
    }

    /** 설정을 다시 읽은 뒤 할 일 (정류장이 곧 내비 목적지이므로 내비도 다시 읽는다). */
    public void onReload(Runnable reloaded) {
        this.reloaded = reloaded;
    }

    public TransitConfig get() {
        return config;
    }

    /** 파일을 다시 읽는다. 위치 레지스트리도 최신 locations.yml로 다시 읽는다 (ref 해석). 읽었으면 true. */
    public boolean reload() {
        try {
            locations.reload();
            var loaded = TransitConfigLoader.load(ServerYaml.load(plugin, FILE), locations.registry());
            loaded.warnings().forEach(warning -> plugin.getLogger().warning(FILE + " " + warning));
            config = loaded;
            plugin.getLogger().info("교통: 버스 정류장 " + loaded.network().stations(TransitMode.BUS).size() + "곳(노선 "
                    + loaded.network().routes().size() + "개), 기차역 " + loaded.network().stations(TransitMode.TRAIN).size()
                    + "곳 (경고 " + loaded.warnings().size() + "개)");
            reloaded.run();
            return true;
        } catch (IOException | RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, FILE + "을 읽지 못했습니다. 이전 설정을 그대로 씁니다.", e);
            return false;
        }
    }
}
