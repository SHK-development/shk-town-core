package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.Phases.T;
import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.*;

import org.bukkit.Bukkit;

/**
 * 재활용(T-CORE-009 1차)과 시청 도움 요청(T-CORE-011)을 workbench 단계 끝에서 확인한다. 생산 시간은 샌드박스에서 1초로 줄인다.
 * 아이템 정의는 서버 저장소 feat/graphics-assets(ed837c6)부터 있다: {@code -ItemsBranch feat/graphics-assets}.
 */
final class RecyclingPhases {
    private static final String REFS = "재활용 기획서(2026.12.01), recycling.yml";
    static final String CAN = "shktown:recycling_empty_can";
    static final String SAPLING = "shktown:logging_sapling";
    static final String TIRE = "shktown:recycling_tire";
    static final String HAMMER_D = "shktown:crafting_hammer_d";
    static final String PIECE = "shktown:recycling_aluminum_piece";
    static final String INGOT = "shktown:smelting_aluminum";
    static final String FIBER = "shktown:recycling_plant_fiber";
    static final String TICKET = "shktown:cityhall_travel_ticket";

    private RecyclingPhases() {}

    static void run(Ctx c) {
        resetBots(c, "s16_recycle");
        var p = c.join("s16_recycle");
        c.scenario("RC-setup", REFS, () -> {
            c.clearInventory(p);
            c.console("shkpro grant " + p.name + " recycling " + Ctx.ADMIN_REASON);
            c.await(() -> owned(c, p, "recycling") == 1, T);
            c.console("shkpro equip " + p.name + " recycling " + Ctx.ADMIN_REASON);
            boolean equipped = c.await(() -> active(c, p, "recycling") == 1, T);
            boolean items = c.main(() -> {
                try {
                    Ctx.item(CAN, 1);
                    Ctx.item(HAMMER_D, 1);
                    return true;
                } catch (RuntimeException e) {
                    return false;
                }
            });
            boolean command = c.main(() -> Bukkit.getPluginCommand("재활용") != null);
            c.check("RC-setup", REFS + ", LICENSE-REQ-013", equipped && items && command,
                    "장착=" + equipped + " CE 아이템=" + items + " /재활용=" + command + " 등급=" + grade(c, p, "recycling"));
        });

        // 빈 캔 3개 + D급 망치 3개 + 1,000원 → 자동 반복 3회 → 재료 부족으로 멈춤.
        // 대상·망치·이용료는 결과와 관계없이 3회분 소모, XP 2×3, 결과물은 알루미늄 조각·주괴만 각각 최대 3개.
        c.scenario("RC-cycle", REFS + " 마·바·자", () -> {
            c.clearInventory(p);
            c.give(p, CAN, 3);
            c.give(p, HAMMER_D, 3);
            c.setBalance(p, 1000);
            long xp0 = xp(c, p, "recycling");
            boolean opened = openHeadless(c, p, "recycling_bench");
            startRecipe(c, p, "empty_can");
            boolean stopped = c.await(() -> wb(c, p, "state").equals("stopped"), 30_000);
            String reason = wb(c, p, "reason");
            int done = wbInt(c, p, "produced") + wbInt(c, p, "failed");
            int pieces = c.count(p, PIECE), ingots = c.count(p, INGOT);
            long xp = xp(c, p, "recycling") - xp0;
            double balance = c.balance(p);
            c.check("RC-cycle", REFS + " 마·바·자", opened && stopped && reason.equals("no_materials") && done == 3
                            && c.count(p, CAN) == 0 && c.count(p, HAMMER_D) == 0 && xp == 6 && balance == 700
                            && pieces <= 3 && ingots <= 3 && successRange(wbInt(c, p, "produced"), pieces + ingots, done),
                    "열림=" + opened + " 멈춤=" + stopped + "(" + reason + ") 완료=" + done + " 성공=" + wb(c, p, "produced")
                            + " 남은 캔=" + c.count(p, CAN) + " 망치=" + c.count(p, HAMMER_D) + " xp+" + xp + " 잔액=" + balance
                            + " 조각=" + pieces + " 주괴=" + ingots);
            c.command(p, "작업대 닫기", null, 300);
        });

        // 결과 칸에는 분해할 물건이 아니라 나올 물건이 한 칸에 하나씩 나올 개수, 확률과 함께 보인다 (24, 25번 칸, 나머지는 빈 칸)
        c.scenario("RC-ui-outputs", REFS + " GUI", () -> {
            c.console("shkworkbench open " + p.name + " recycling_bench");
            c.await(() -> topSize(p) == 54, T);
            c.command(p, "작업대 레시피 empty_can", null, 300);
            c.ticks(10);
            String shown = icon(c, p, 24) + "|" + icon(c, p, 25) + "|" + icon(c, p, 26);
            String amounts = lore(c, p, 24) + "|" + lore(c, p, 25);
            c.check("RC-ui-outputs", REFS + " GUI", shown.equals(PIECE + "|" + INGOT + "|") && amounts.matches("└ 획득 +\\| 0-1개 +\\| [5-9]\\d%\\|└ 획득 +\\| 0-1개 +\\| \\d+%"),
                    "칸=" + shown + " 설명=" + amounts);
            c.run(() -> p.player().closeInventory());
        });

        // 3급은 준2급 품목(타이어)을 시작할 수 없다 → 재료 그대로
        c.scenario("RC-grade-lock", REFS + " 다", () -> {
            c.clearInventory(p);
            c.give(p, TIRE, 1);
            c.give(p, "shktown:crafting_hammer_c", 1);
            c.setBalance(p, 1000);
            openHeadless(c, p, "recycling_bench");
            var lines = c.commandAny(p, "작업대 레시피 tire", 3000, "등급", "선택", "없는");
            c.command(p, "작업대 시작", null, 500);
            c.ticks(40);
            c.check("RC-grade-lock", REFS + " 다 e", !wb(c, p, "state").equals("running") && c.count(p, TIRE) == 1
                            && c.balance(p) == 1000,
                    "응답=" + lines + " 상태=" + wb(c, p, "state") + " 타이어=" + c.count(p, TIRE) + " 잔액=" + c.balance(p));
            c.command(p, "작업대 닫기", null, 300);
        });

        // 작업 중 피격 → 취소, 대상·망치·이용료 유지, XP 없음 (cancel-on-damage). 주기를 길게 두려고 묘목(샌드박스 1초)을
        // 시작한 같은 틱에 피해를 준다.
        c.scenario("RC-damage-cancel", REFS + " 마 (피격 취소)", () -> {
            c.clearInventory(p);
            c.give(p, SAPLING, 1);
            c.give(p, HAMMER_D, 1);
            c.setBalance(p, 1000);
            long xp0 = xp(c, p, "recycling");
            openHeadless(c, p, "recycling_bench");
            c.command(p, "작업대 레시피 sapling", null, 300);
            c.run(() -> {
                p.player().performCommand("작업대 시작");
                p.player().damage(1.0);
            });
            c.ticks(40);
            c.check("RC-damage-cancel", REFS + " 마", wb(c, p, "reason").equals("damaged") && c.count(p, SAPLING) == 1
                            && c.count(p, HAMMER_D) == 1 && c.balance(p) == 1000 && xp(c, p, "recycling") == xp0
                            && c.count(p, FIBER) == 0,
                    "상태=" + wb(c, p, "state") + "(" + wb(c, p, "reason") + ") 묘목=" + c.count(p, SAPLING) + " 망치="
                            + c.count(p, HAMMER_D) + " 잔액=" + c.balance(p) + " xp+" + (xp(c, p, "recycling") - xp0));
            c.command(p, "작업대 닫기", null, 300);
            c.clearInventory(p);
        });

        // 시청: 기본 꺼짐(cityhall.enabled: false)이라 /시청도움은 안내만 한다
        c.scenario("CH-disabled-by-default", "POLICIES-POL-053, config.yml cityhall", () -> {
            var lines = c.commandAny(p, "시청도움", 3000, "운영하지 않", "요청했");
            c.check("CH-disabled-by-default", "POLICIES-POL-053", Ctx.has(lines, "운영하지 않"), "응답=" + lines);
        });
    }

    /** 성공(하나라도 얻은 주기) 수는 결과물 총수로 범위만 맞춰 본다: 얻은 게 없으면 0, 있으면 1 이상이고 결과물 수·주기 수 이하. */
    private static boolean successRange(int successes, int items, int cycles) {
        return items == 0 ? successes == 0 : successes >= 1 && successes <= Math.min(items, cycles);
    }
}
