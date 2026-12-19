package kr.shkworld.shktown.config.time;

import kr.shkworld.shktown.core.alpha.ConfigVersion;
import kr.shkworld.shktown.core.time.TimeScale;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.nio.file.Files;
import java.util.TreeMap;
import java.util.logging.Level;

/**
 * 지금 적용된 time.yml의 버전 (POL-110 D, alpha-data.md): 파일 해시와 활동별 적용 배율·리셋 주기. {@link TimeSettings#reload}
 * 뒤에 {@link #refresh}로 갱신한다 (두 번 읽으므로 그 사이 파일이 바뀌면 해시가 한 걸음 앞설 수 있다). 배율은 {@link TimeSettings#factor}가
 * 돌려주는 실제 적용 값이고, 리셋 주기는 파일에 적힌 글자 그대로다 (읽을 수 없는 값은 24h로 대체되지만 여기에는 적힌 값이 남는다).
 * 메인 스레드 전용.
 */
public final class TimeConfigVersion {
    private final JavaPlugin plugin;
    private volatile ConfigVersion current;

    public TimeConfigVersion(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    /** 마지막으로 읽은 버전. 한 번도 읽지 못했으면 null. */
    public ConfigVersion current() {
        return current;
    }

    /** time.yml을 읽어 현재 버전으로 삼는다. 읽지 못하면 이전 버전을 두고 null을 돌려준다. */
    public ConfigVersion refresh() {
        try {
            var bytes = Files.readAllBytes(plugin.getDataFolder().toPath().resolve(TimeSettings.FILE));
            // YAML로 읽히는 파일만 버전으로 남긴다
            new YamlConfiguration().loadFromString(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
            var applied = new TreeMap<String, String>();
            for (var activity : TimeScale.ACTIVITIES) {
                applied.put(activity, Double.toString(TimeSettings.factor(activity)));
            }
            // 리셋 주기는 실제로 쓰는 값(잘못된 값이면 24h로 바뀐 뒤)을 남긴다. 예: PT2H
            applied.put("reset.daily-quest", TimeSettings.dailyQuest().duration().toString());
            applied.put("reset.slaughter", TimeSettings.slaughter().duration().toString());
            current = ConfigVersion.of(TimeSettings.FILE, bytes, applied);
            return current;
        } catch (IOException | InvalidConfigurationException | RuntimeException error) {
            plugin.getLogger().log(Level.WARNING, "[알파 데이터] " + TimeSettings.FILE + " 버전을 읽지 못했습니다.", error);
            return null;
        }
    }
}
