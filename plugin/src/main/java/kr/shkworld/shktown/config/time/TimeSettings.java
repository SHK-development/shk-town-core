package kr.shkworld.shktown.config.time;

import kr.shkworld.shktown.core.time.ResetPeriod;
import kr.shkworld.shktown.core.time.TimeScale;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Instant;
import java.time.ZoneId;
import java.util.logging.Level;

/**
 * 시간 배율과 리셋 주기 (time.yml). 활동 코드는 시간을 쓰는 순간 여기의 {@link #ticks}·{@link #millis}·{@link #seconds}·
 * {@link #factor}를 한 줄로 불러 배율을 곱한다. 값은 설정을 읽을 때 미리 곱해 두지 않으므로 {@link #reload}만으로 다음 사용부터 바뀐다.
 *
 * <p>플러그인 하나에 설정 하나라 static으로 둔다 (파일을 읽기 전과 단위 테스트에서는 배율 1.0·24시간).
 * 읽기에 실패하면 이전 값을 그대로 둔다.
 */
public final class TimeSettings {
    public static final String FILE = "time.yml";

    private static volatile TimeScale scale = TimeScale.NONE;
    private static volatile ResetPeriod dailyQuest = ResetPeriod.DAILY;

    private TimeSettings() {}

    public static int ticks(String activity, int ticks) {
        return scale.ticks(activity, ticks);
    }

    public static long millis(String activity, long millis) {
        return scale.millis(activity, millis);
    }

    public static long seconds(String activity, long seconds) {
        return scale.seconds(activity, seconds);
    }

    public static double factor(String activity) {
        return scale.factor(activity);
    }

    /** 일일 납품(채광·벌목·낚시)의 이번 기간 번호 (기간이 시작된 epoch 초). 저장·비교는 이 값으로 한다. */
    public static long dailyQuestPeriod(Instant now, ZoneId zone) {
        return dailyQuest.periodStart(now, zone);
    }

    /** time.yml을 읽어 적용한다. 파일이 없으면 기본 파일을 만든다. 읽었으면 true, 못 읽으면 이전 값을 두고 false. */
    public static boolean reload(JavaPlugin plugin) {
        try {
            var path = plugin.getDataFolder().toPath().resolve(FILE);
            if (Files.notExists(path)) {
                plugin.saveResource(FILE, false);
            }
            var yaml = new YamlConfiguration();
            yaml.load(path.toFile());
            var section = yaml.getConfigurationSection("scale");
            var parsed = TimeScale.parse(section == null ? null : section.getValues(false));
            parsed.warnings().forEach(warning -> plugin.getLogger().warning(FILE + " " + warning));
            var period = ResetPeriod.DAILY;
            var text = yaml.getString("reset.daily-quest");
            if (text == null) {
                plugin.getLogger().warning(FILE + " reset.daily-quest가 없어 24h로 씁니다.");
            } else {
                try {
                    period = ResetPeriod.parse(text);
                } catch (IllegalArgumentException | ArithmeticException error) {
                    plugin.getLogger().warning(FILE + " reset.daily-quest를 읽을 수 없어 24h로 씁니다: " + error.getMessage());
                }
            }
            scale = parsed.scale();
            dailyQuest = period;
            plugin.getLogger().info("시간 설정: 배율 " + describe(parsed.scale()) + ", 일일 납품 리셋 " + period.duration());
            return true;
        } catch (IOException | InvalidConfigurationException | RuntimeException error) {
            plugin.getLogger().log(Level.WARNING, FILE + "을 읽지 못했습니다. 이전 값을 씁니다.", error);
            return false;
        }
    }

    private static String describe(TimeScale value) {
        var text = new StringBuilder();
        for (var activity : TimeScale.ACTIVITIES) {
            if (value.factor(activity) != 1.0) {
                text.append(text.isEmpty() ? "" : ", ").append(activity).append('=').append(value.factor(activity));
            }
        }
        return text.isEmpty() ? "모두 1.0" : text.toString();
    }
}
