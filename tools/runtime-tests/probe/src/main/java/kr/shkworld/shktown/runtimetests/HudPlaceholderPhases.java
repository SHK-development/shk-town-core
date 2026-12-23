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
        c.scenario("HP-money", "잔액 HUD 축약 값", () -> {
            var seen = new java.util.ArrayList<String>();
            for (long balance : new long[]{0, 9_999, 12_999, 1_239_999, 250_000_000}) {
                c.setBalance(p, balance);
                // BetterHud처럼 메인 스레드 밖에서 읽는다
                seen.add(java.util.concurrent.CompletableFuture.supplyAsync(() -> (Bukkit.isPrimaryThread() ? "main:" : "")
                        + PlaceholderAPI.setPlaceholders(p.player(), "%shktown_money_short%")).get(5, java.util.concurrent.TimeUnit.SECONDS));
            }
            c.check("HP-money", "비동기로 읽어도 잔액이 만·억 단위로 나온다",
                    seen.equals(java.util.List.of("0", "9,999", "1.2만", "123만", "2.5억")), seen.toString());
        });
    }
}
