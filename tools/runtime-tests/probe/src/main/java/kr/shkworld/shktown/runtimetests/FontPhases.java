package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.Phases.T;

import me.clip.placeholderapi.PlaceholderAPI;
import org.bukkit.Bukkit;
import org.bukkit.event.inventory.InventoryType;

/**
 * 플레이어별 UI 글꼴 설정 검증 (`ui.font`, `/글꼴`, `%shktown_ui_font%`). PlaceholderAPI가 있는 `stack` 단계 끝에서 실행한다.
 * 글꼴 팩 훅(`ui.font-hooks`)과 `/shkui open`의 실제 Glyphwork 메뉴 열기는 샌드박스에 해당 플러그인이 없어 검증하지 않는다.
 */
final class FontPhases {
    static final String REFS = "UI-font (player_settings ui.font)";

    private FontPhases() {}

    static String font(Ctx c, Bot bot) {
        return c.main(() -> PlaceholderAPI.setPlaceholders(Bukkit.getOfflinePlayer(bot.id), "%shktown_ui_font%"));
    }

    static void run(Ctx c) {
        var p = c.join("font_bot");

        c.scenario("UI-font-default", REFS, () -> {
            // 미설정이면 설정 파일의 기본 글꼴(기본 vanilla). 글꼴 이름 없이 치면 고를 수 있는 설정 화면이 열린다
            c.run(() -> p.player().performCommand("글꼴"));
            boolean opened = c.await(() -> p.player().getOpenInventory().getType() == InventoryType.CHEST, T);
            c.run(() -> p.player().closeInventory());
            c.check("UI-font-default", "미설정 기본값", font(c, p).equals("vanilla") && opened,
                    "placeholder=" + font(c, p) + " 설정 화면=" + opened);
        });

        c.scenario("UI-font-set", REFS, () -> {
            var text = c.command(p, "글꼴 galmuri", "바꿨", T);
            c.check("UI-font-set", "글꼴 변경", font(c, p).equals("galmuri") && Ctx.has(text, "바꿨"),
                    "placeholder=" + font(c, p) + " 안내=" + text);
        });

        c.scenario("UI-font-bad", REFS, () -> {
            var text = c.command(p, "글꼴 comic", "/글꼴", T);
            c.check("UI-font-bad", "없는 글꼴은 거부하고 이전 값 유지", font(c, p).equals("galmuri") && Ctx.has(text, "/글꼴"),
                    "placeholder=" + font(c, p) + " 안내=" + text);
        });

        c.scenario("UI-font-rejoin", REFS, () -> {
            // 재접속하면 DB에서 다시 읽어 같은 글꼴을 돌려준다
            c.run(p::quit);
            c.sleep(500);
            var again = c.join("font_bot");
            boolean back = c.await(() -> font(c, again).equals("galmuri"), 10_000);
            c.check("UI-font-rejoin", "재접속 후 저장값 복원", back, "placeholder=" + font(c, again));
            c.command(again, "글꼴 vanilla", "바꿨", T);
        });
    }
}
