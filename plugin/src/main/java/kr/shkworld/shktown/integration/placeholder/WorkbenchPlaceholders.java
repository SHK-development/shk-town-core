package kr.shkworld.shktown.integration.placeholder;

import kr.shkworld.shktown.listener.workbench.WorkbenchScene;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.workbench.WorkbenchBoard;
import kr.shkworld.shktown.service.workbench.WorkbenchEngine;
import kr.shkworld.shktown.service.workbench.WorkbenchMaterials;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Locale;

/**
 * {@code %shkworkbench_<키>%}: 열린 작업대의 읽기 전용 상태 (UI 연동 규약, workbench.md).
 * state(closed|idle|running|stopped), station, station_name, recipe, recipe_name, progress(0~100, 소수 첫째 자리까지),
 * elapsed, remaining(초, 소수 1자리), duration(초, 정수면 소수 없이), produced, failed, rate(성공률 %, 소수점 버림. 확률을 숨기면 빈 글), reason,
 * last(success|failure),
 * input_<1~10>_(material|name|required|owned), output_material, output_name ({@link WorkbenchMaterials}).
 * Glyphwork 화면으로 연 작업대는 목록, 필터, 재료, 결과 값이 더 있다 ({@link WorkbenchBoard}).
 */
public final class WorkbenchPlaceholders extends PlaceholderExpansion {
    private final JavaPlugin plugin;
    private final WorkbenchEngine engine;
    private final WorkbenchScene scene;
    private final Messages messages;

    public WorkbenchPlaceholders(JavaPlugin plugin, WorkbenchEngine engine, WorkbenchScene scene, Messages messages) {
        this.plugin = plugin;
        this.engine = engine;
        this.scene = scene;
        this.messages = messages;
    }

    @Override
    public String getIdentifier() {
        return "shkworkbench";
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
        var key = params.toLowerCase(Locale.ROOT);
        if (key.equals("save_stats")) {
            // 서버 전체 주기 저장 통계 "횟수,평균us,최대us,10ms초과" (QA G-4 측정용, 플레이어 무관)
            return engine.saveStats();
        }
        if (player == null) {
            return "";
        }
        var onScreen = scene.value(player.getUniqueId(), key);
        if (onScreen.isPresent()) {
            return onScreen.get();
        }
        if (key.startsWith("input_") || key.startsWith("output_")) {
            return engine.materials(player.getUniqueId()).value(key);
        }
        var s = engine.status(player.getUniqueId());
        return switch (key) {
            case "state" -> s.state();
            case "station" -> s.station();
            case "station_name" -> s.stationName();
            case "recipe" -> s.recipe();
            case "recipe_name" -> s.recipeName();
            case "progress" -> WorkbenchBoard.progress(s.progress());
            case "elapsed" -> one(s.elapsedSeconds());
            case "duration" -> WorkbenchBoard.seconds(s.cycleSeconds());
            case "remaining" -> one(Math.max(0, s.cycleSeconds() - s.elapsedSeconds()));
            case "produced" -> String.valueOf(s.produced());
            case "failed" -> String.valueOf(s.failed());
            // 확률을 숨기는 설정이면 빈 글 (메뉴는 이 값이 비면 성공률 줄을 숨긴다)
            case "rate" -> messages.showsChances() ? WorkbenchBoard.percent(s.successRate()) : "";
            case "reason" -> s.reason();
            case "last" -> s.last();
            default -> null;
        };
    }

    private static String one(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }
}
