package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.Phases.T;

import me.clip.placeholderapi.PlaceholderAPI;
import org.bukkit.Bukkit;

/**
 * 플레이어 개인 설정 검증 (HUD·BGM·효과음·힌트, `player_settings`, `/설정 <항목ID> <켜기|끄기>`, `%shktown_setting_*%`).
 * PlaceholderAPI가 있는 `stack` 단계 끝에서 실행한다. 실제 소리·HUD 표시·클라이언트 화면은 검증하지 않는다.
 */
final class PrefPhases {
    static final String REFS = "개인 설정 (player_settings ui.hud 등)";

    private PrefPhases() {}

    static String value(Ctx c, Bot bot, String name) {
        return c.main(() -> PlaceholderAPI.setPlaceholders(Bukkit.getOfflinePlayer(bot.id), "%shktown_setting_" + name + "%"));
    }

    static void run(Ctx c) {
        var p = c.join("pref_bot");

        c.scenario("UI-pref-default", REFS, () -> {
            boolean all = value(c, p, "hud").equals("true") && value(c, p, "bgm").equals("true")
                    && value(c, p, "sfx").equals("true") && value(c, p, "hints").equals("true");
            c.check("UI-pref-default", "저장값이 없으면 모두 켜짐", all,
                    "hud=" + value(c, p, "hud") + " bgm=" + value(c, p, "bgm") + " sfx=" + value(c, p, "sfx")
                            + " hints=" + value(c, p, "hints"));
        });

        c.scenario("UI-pref-off", REFS, () -> {
            var text = c.command(p, "설정 audio.sfx 끄기", "껐습니다", T);
            c.command(p, "설정 ui.hints 끄기", "껐습니다", T);
            boolean ok = value(c, p, "sfx").equals("false") && value(c, p, "hints").equals("false")
                    && value(c, p, "hud").equals("true") && value(c, p, "bgm").equals("true");
            c.check("UI-pref-off", "꺼진 항목만 꺼지고 나머지는 유지", ok && Ctx.has(text, "껐습니다"),
                    "sfx=" + value(c, p, "sfx") + " hints=" + value(c, p, "hints") + " hud=" + value(c, p, "hud")
                            + " 안내=" + text);
        });

        c.scenario("UI-pref-bad", REFS, () -> {
            var text = c.command(p, "설정 ui.nope 끄기", "알 수 없는", T);
            c.check("UI-pref-bad", "없는 항목은 거부하고 값 유지", Ctx.has(text, "알 수 없는") && value(c, p, "sfx").equals("false"),
                    "안내=" + text + " sfx=" + value(c, p, "sfx"));
        });

        c.scenario("UI-pref-rejoin", REFS, () -> {
            // 재접속하면 DB에서 다시 읽어 같은 값을 돌려준다
            c.run(p::quit);
            c.sleep(500);
            var again = c.join("pref_bot");
            boolean back = c.await(() -> value(c, again, "sfx").equals("false") && value(c, again, "hints").equals("false"), 10_000);
            c.check("UI-pref-rejoin", "재접속 후 저장값 복원", back,
                    "sfx=" + value(c, again, "sfx") + " hints=" + value(c, again, "hints") + " hud=" + value(c, again, "hud"));
            c.command(again, "설정 audio.sfx 켜기", "켰습니다", T);
            c.command(again, "설정 ui.hints 켜기", "켰습니다", T);
            c.check("UI-pref-on", "다시 켜면 true",
                    value(c, again, "sfx").equals("true") && value(c, again, "hints").equals("true"),
                    "sfx=" + value(c, again, "sfx") + " hints=" + value(c, again, "hints"));
        });
    }
}
