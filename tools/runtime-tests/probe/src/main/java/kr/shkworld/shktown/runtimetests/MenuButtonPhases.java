package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.BenchPlacePhases.worker;
import static kr.shkworld.shktown.runtimetests.Phases.T;
import static kr.shkworld.shktown.runtimetests.WorkbenchScenePhases.pressAt;
import static kr.shkworld.shktown.runtimetests.WorkbenchScenePhases.spotNow;

import java.util.List;

/**
 * 생활 직업 화면의 단추를 실제로 누른다: 도축장 입장, 농사 라이센스 구매, 상점의 팔기 (프리알파 재검증 59·42·17).
 * {@code workbench-scene} 단계에서 돈다. 자리는 서버 저장소 메뉴의 hitbox x·y다.
 */
final class MenuButtonPhases {
    private static final String LUMBER = "shktown:woodworking_lumber_e";
    private static final String LOG = "shktown:log_e";
    private static final String COAL = "shktown:mining_coal";

    private MenuButtonPhases() {
    }

    static void run(Ctx c) {
        c.scenario("MB-slaughter-entry", "프리알파 재검증 59", () -> slaughterEntry(c));
        c.scenario("MB-shop-sell", "프리알파 재검증 17", () -> shopSell(c));
        c.scenario("MB-item-text", "프리알파 재검증 33·57", () -> itemText(c));
    }

    /** 수련서의 거래 불가 줄은 붉은색이고, 도축용 칼은 공격 수치를 설명에서 숨긴다. */
    private static void itemText(Ctx c) {
        var red = net.kyori.adventure.text.format.TextColor.color(0xFF5A5A);
        var manual = c.main(() -> Ctx.item("shktown:logging_manual", 1));
        boolean marked = manual.lore() != null && manual.lore().stream().anyMatch(line -> colored(line, "거래 불가", null, red));
        var knife = c.main(() -> Ctx.item("shktown:slaughter_knife", 1));
        var display = knife.getData(io.papermc.paper.datacomponent.DataComponentTypes.TOOLTIP_DISPLAY);
        boolean hidden = display != null && display.hiddenComponents().contains(
                io.papermc.paper.datacomponent.DataComponentTypes.ATTRIBUTE_MODIFIERS);
        c.check("MB-item-text", "프리알파 재검증 33·57", marked && hidden, "수련서 거래 불가 붉은색=" + marked + " 칼 공격 수치 숨김=" + hidden);
    }

    private static boolean colored(net.kyori.adventure.text.Component part, String text, net.kyori.adventure.text.format.TextColor above,
                                   net.kyori.adventure.text.format.TextColor color) {
        var own = part.color() == null ? above : part.color();
        return part instanceof net.kyori.adventure.text.TextComponent leaf && leaf.content().contains(text) && color.equals(own)
                || part.children().stream().anyMatch(child -> colored(child, text, own, color));
    }

    private static void slaughterEntry(Ctx c) {
        var p = c.join("mb_meat");
        c.clearInventory(p);
        c.console("shklicense revoke mb_meat skinning " + Ctx.ADMIN_REASON);
        c.give(p, SlaughterPhases.TICKET, 1);
        c.console("glyphwork menu shk-slaughter-entry " + p.name);
        boolean tab = c.await(() -> spotNow(c, p, 92, 0) || spotNow(c, p, 8, 0), T);
        if (spotNow(c, p, 92, 0)) {
            pressAt(c, p, 92, 0);
        }
        c.ticks(60);
        var state = state(c, p);
        boolean hidden = !spotNow(c, p, 16, 126);
        c.console("shknpc " + p.name + " 도축장 입장 닭"); // 단추가 보내는 명령을 직접 보내도 들어갈 수 없다
        c.ticks(40);
        boolean stays = c.count(p, SlaughterPhases.TICKET) == 1 && SlaughterPhases.animalsOf(c, p).isEmpty();

        c.console("shklicense give " + p.name + " skinning " + Ctx.ADMIN_REASON);
        c.console("glyphwork menu shk-slaughter-entry " + p.name);
        c.await(() -> spotNow(c, p, 92, 0), T);
        if (spotNow(c, p, 92, 0)) {
            pressAt(c, p, 92, 0);
        }
        boolean shown = c.await(() -> spotNow(c, p, 16, 126), T);
        var ready = state(c, p);
        if (shown) {
            pressAt(c, p, 16, 126);
        }
        boolean entered = c.await(() -> !SlaughterPhases.animalsOf(c, p).isEmpty(), T);
        int tickets = c.count(p, SlaughterPhases.TICKET);
        c.check("MB-slaughter-entry", "라이센스가 없으면 입장 단추가 없고 입장권도 그대로, 있으면 단추로 들어간다",
                tab && hidden && !state.equals("ready") && stays && shown && entered && tickets == 0,
                "라이센스 없음: 상태=" + state + " 단추 없음=" + hidden + " 명령도 거절=" + stays + " / 있음: 상태=" + ready + " 단추=" + shown
                        + " 입장=" + entered + " 남은 입장권=" + tickets);
        c.run(p::quit); // 우리를 비운다
        c.ticks(20);
    }

    private static String state(Ctx c, Bot p) {
        return HealthPhases.ph(c, p.id, "status_skinning_enter_chicken_state");
    }

    /** 농사가 켜진 {@code farming} 단계에서 돈다. */
    static void farmingLicense(Ctx c) {
        var p = c.join("mb_farm");
        c.clearInventory(p);
        c.console("shklicense revoke mb_farm farming " + Ctx.ADMIN_REASON);
        c.ticks(20);
        c.give(p, LOG, 30);
        c.give(p, COAL, 29);
        c.setBalance(p, 100_000);
        c.console("glyphwork menu shk-farming-shop " + p.name);
        c.await(() -> spotNow(c, p, 92, 0), T);
        pressAt(c, p, 92, 0);
        boolean offered = c.await(() -> spotNow(c, p, 16, 160), T);
        pressAt(c, p, 16, 160);
        boolean asked = c.await(() -> spotNow(c, p, 48, 144), T);
        pressAt(c, p, 128, 144);
        boolean cancelled = c.await(() -> spotNow(c, p, 16, 160) && !spotNow(c, p, 48, 144), T);

        pressAt(c, p, 16, 160);
        c.await(() -> spotNow(c, p, 48, 144), T);
        c.run(p::take);
        pressAt(c, p, 48, 144);
        c.ticks(40);
        var shown = PlayedScreenPhases.texts(c, p);
        boolean chat = c.main(() -> !p.chat.isEmpty());
        var why = c.main(() -> List.copyOf(p.take()));
        boolean kept = c.balance(p) == 100_000 && c.count(p, LOG) == 30 && c.count(p, COAL) == 29;

        c.give(p, COAL, 1);
        c.await(() -> spotNow(c, p, 16, 160), T);
        pressAt(c, p, 16, 160);
        c.await(() -> spotNow(c, p, 48, 144), T);
        pressAt(c, p, 48, 144);
        boolean bought = c.await(() -> c.coreScalar(
                "SELECT COUNT(*) FROM life_license_progress WHERE player_uuid = ? AND license_id = 'farming'", p.id.toString()) == 1, T);
        boolean changed = c.await(() -> !spotNow(c, p, 16, 160) && !spotNow(c, p, 48, 144), T);
        boolean paid = c.balance(p) == 0 && c.count(p, LOG) == 0 && c.count(p, COAL) == 0;
        c.check("MB-farming-license", "구매 단추, 취소, 재료 부족, 구매 뒤 같은 화면에서 단추가 사라짐",
                offered && asked && cancelled && kept && !why.isEmpty() && bought && paid && changed,
                "구매 단추=" + offered + " 확인=" + asked + " 취소=" + cancelled + " 석탄 29개로 누르면 그대로=" + kept + " 안내=" + why + " 채팅=" + chat + " 화면 글=" + shown
                        + " 구매=" + bought + " 값을 냄=" + paid + " 화면이 바뀜=" + changed);
        PlayedScreenPhases.farmingPromotion(c, p);
    }

    /** 상점의 상품 화면에서 수량을 올리고 파는 단추를 누른다. 상점 가격은 run.ps1이 고정가로 바꾼다. */
    private static void shopSell(Ctx c) {
        var p = worker(c, "mb_seller", "woodworking");
        c.give(p, LUMBER, 3);
        c.setBalance(p, 0);
        c.console("glyphwork menu shk-woodworking-shop " + p.name);
        c.await(() -> spotNow(c, p, 8, 64), T);
        // 시세 그래프: 목록에서 열고, 구분과 기간을 바꾸고, 목록으로 돌아온다
        pressAt(c, p, 61, 68);
        boolean graph = c.await(() -> spotNow(c, p, 52, 48) && spotNow(c, p, 188, 48), T);
        if (graph) {
            pressAt(c, p, 52, 48);
            pressAt(c, p, 188, 48);
            graph = !spotNow(c, p, 52, 48) && !spotNow(c, p, 188, 48) && spotNow(c, p, 8, 48) && spotNow(c, p, 144, 48);
            pressAt(c, p, 8, 20);
            graph &= c.await(() -> spotNow(c, p, 8, 64), T);
        }
        boolean graphed = graph;
        pressAt(c, p, 8, 64);
        boolean detail = c.await(() -> spotNow(c, p, 208, 76), T);
        boolean none = !spotNow(c, p, 128, 114); // 수량 0이면 팔 수 없다
        pressAt(c, p, 208, 76);
        pressAt(c, p, 16, 76);
        boolean minus = !spotNow(c, p, 128, 114);
        pressAt(c, p, 128, 94);
        boolean over = !spotNow(c, p, 128, 114); // 가진 것보다 많으면 팔 수 없다
        pressAt(c, p, 72, 94);
        pressAt(c, p, 208, 76);
        boolean sell = c.await(() -> spotNow(c, p, 128, 114), T);
        c.run(p::take);
        pressAt(c, p, 128, 114);
        boolean sold = c.await(() -> c.count(p, LUMBER) == 2, T);
        c.ticks(20);
        double money = c.balance(p);
        boolean all = c.await(() -> spotNow(c, p, 8, 140), T);
        if (all) {
            pressAt(c, p, 8, 140);
        }
        boolean emptied = c.await(() -> c.count(p, LUMBER) == 0, T);
        c.ticks(20);
        double total = c.balance(p);
        boolean clean = p.chat.stream().noneMatch(line -> line.contains("UltimateShop")); // 재검증 36
        c.check("MB-shop-sell", "파는 단추는 고른 수만, 모두 팔기는 남은 것을 팔고 그만큼 돈이 들어온다",
                graphed && detail && none && minus && over && sell && sold && money > 0 && emptied && total == money * 3 && clean,
                "채팅에 UltimateShop 없음=" + clean + " 시세 그래프=" + graphed + " 수량 빼기=" + minus + " 가진 것보다 많음=" + over + " 상품 화면=" + detail + " 수량 0이면 단추 없음=" + none + " 단추=" + sell + " 1개 팔림=" + sold + "(" + money + "원) 모두 팔기=" + emptied
                        + "(합계 " + total + "원) 안내=" + c.main(() -> List.copyOf(p.take())));
        c.run(() -> de.flyingfinger.glyphwork.api.Glyphwork.get().close(p.player()));
    }
}
