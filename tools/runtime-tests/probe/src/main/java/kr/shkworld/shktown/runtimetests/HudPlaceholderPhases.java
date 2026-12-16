package kr.shkworld.shktown.runtimetests;

import me.clip.placeholderapi.PlaceholderAPI;
import org.bukkit.Bukkit;

/**
 * HUD 값이 PlaceholderAPI 경로로 실제 나오는지 확인한다 (QA L4-16 후속: 모듈 값은 있어도 PAPI 연결이 빠질 수 있다).
 * PlaceholderAPI가 있는 {@code stack} 단계 끝에서 실행한다. BetterHud 화면 표시는 검증하지 않는다.
 */
final class HudPlaceholderPhases {
    private HudPlaceholderPhases() {}

    static void run(Ctx c) {
        var p = c.join("hud_bot");
        c.scenario("HP-placeholder", "POL-048·058 공통 체력 HUD 값", () -> {
            var value = c.main(() -> PlaceholderAPI.setPlaceholders(Bukkit.getOfflinePlayer(p.id),
                    "%shktown_health%|%shktown_health_current%|%shktown_health_max%"));
            var parts = value.split("\\|", -1);
            boolean ok = parts.length == 3 && parts[0].matches("\\d+/\\d+") && parts[1].matches("\\d+")
                    && parts[2].matches("\\d+") && parts[0].equals(parts[1] + "/" + parts[2]);
            c.check("HP-placeholder", "접속 직후 체력 값이 비어 있지 않고 현재/최대가 맞다", ok, value);
        });
    }
}
