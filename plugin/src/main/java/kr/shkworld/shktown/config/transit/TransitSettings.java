package kr.shkworld.shktown.config.transit;

import kr.shkworld.shktown.config.ServerYaml;
import kr.shkworld.shktown.config.location.Locations;
import kr.shkworld.shktown.core.transit.TransitConfig;
import kr.shkworld.shktown.core.transit.TransitMode;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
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
    private final List<Runnable> reloaded = new ArrayList<>();

    public TransitSettings(JavaPlugin plugin, Locations locations) {
        this.plugin = plugin;
        this.locations = locations;
    }

    /** 설정을 다시 읽은 뒤 할 일을 더한다 (내비 목적지, 정류장에 세워 둔 버스·택시). */
    public void onReload(Runnable reloaded) {
        this.reloaded.add(reloaded);
    }

    public TransitConfig get() {
        return config;
    }

    private TransitConfig load() throws IOException {
        var yaml = ServerYaml.load(plugin, FILE);
        return TransitConfigLoader.load(yaml, taxiMap(yaml.getString(TransitConfigLoader.MAP_FILE, "").trim()), locations.registry());
    }

    /** 약도 파일. 그림과 함께 다른 플러그인 폴더에 있으며, 없거나 읽지 못하면 약도만 빠진다. */
    private YamlConfiguration taxiMap(String path) {
        var yaml = new YamlConfiguration();
        if (path.isEmpty()) {
            return yaml;
        }
        var file = new File(plugin.getDataFolder().getParentFile(), path);
        if (!file.isFile()) {
            plugin.getLogger().info(FILE + " " + TransitConfigLoader.MAP_FILE + ": " + path + "이(가) 없어 택시 목적지를 목록 화면으로 보여 줍니다.");
            return yaml;
        }
        try {
            yaml.load(file);
            return yaml;
        } catch (IOException | InvalidConfigurationException e) {
            plugin.getLogger().log(Level.WARNING, FILE + " " + TransitConfigLoader.MAP_FILE + ": " + path
                    + "을(를) 읽지 못해 택시 목적지를 목록 화면으로 보여 줍니다.", e);
            return new YamlConfiguration();
        }
    }

    /** 파일을 다시 읽는다. 위치 레지스트리도 최신 locations.yml로 다시 읽는다 (ref 해석). 읽었으면 true. */
    public boolean reload() {
        try {
            locations.reload();
            var loaded = load();
            loaded.warnings().forEach(warning -> plugin.getLogger().warning(FILE + " " + warning));
            config = loaded;
            plugin.getLogger().info("교통: 버스 정류장 " + loaded.network().stations(TransitMode.BUS).size() + "곳(노선 "
                    + loaded.network().routes().size() + "개), 기차역 " + loaded.network().stations(TransitMode.TRAIN).size()
                    + "곳, 택시 승강장 " + loaded.network().stations(TransitMode.TAXI).size() + "곳, 택시 목적지 건물 "
                    + loaded.network().stations(TransitMode.BUILDING).size() + "곳 (경고 " + loaded.warnings().size() + "개)");
            reloaded.forEach(Runnable::run);
            return true;
        } catch (IOException | RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, FILE + "을 읽지 못했습니다. 이전 설정을 그대로 씁니다.", e);
            return false;
        }
    }
}
