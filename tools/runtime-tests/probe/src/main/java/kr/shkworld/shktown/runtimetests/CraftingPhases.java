package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.Phases.T;
import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.*;

import kr.shkworld.shktown.integration.craftengine.CustomItems;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.momirealms.craftengine.bukkit.api.CraftEngineItems;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 제작(전문 라이센스) 주기: 망치·도면·도면 보호권·이용료·경험치 (crafting.md, CRAFT-REQ-011·014·017).
 * 샌드박스 전용으로 crafting.yml의 확률을 결정적으로 바꿔 둔다 (run.ps1 crafting 단계, 생산 1초):
 * axe_e 성공 100%, pickaxe_e·rod_e 성공 0%·재료 파괴 0%·망치 소모 0%, sickle_e 성공 0%·재료 파괴 0%·실패 시 망치 소모 100%,
 * lockpick_old 3급 해금·성공 0%·재료 파괴 0%·망치 소모 0%.
 * 아이템 정의는 서버 저장소 feat/crafting-items(ccf0531)부터 있다: {@code -ItemsBranch feat/crafting-items}.
 */
final class CraftingPhases {
    private static final String REFS = "crafting.md, crafting.yml";
    private static final String BOT = "s17_craft";
    static final String COPPER = "shktown:smelting_copper_ingot";
    static final String LUMBER = "shktown:woodworking_lumber_e";
    static final String HAMMER_E = "shktown:crafting_hammer_e";
    static final String HAMMER_D = "shktown:crafting_hammer_d";
    static final String PROTECT = "shktown:crafting_blueprint_protect";
    static final String BP_AXE = "shktown:blueprint_axe_e";
    static final String BP_PICKAXE = "shktown:blueprint_pickaxe_e";
    static final String BP_ROD = "shktown:blueprint_rod_e";
    static final String BP_SICKLE = "shktown:blueprint_sickle_e";
    static final String AXE = "shktown:logging_axe_e";
    static final String PICKAXE = "shktown:mining_pickaxe_e";
    static final String ROD = "shktown:fishing_rod_e";
    static final String SICKLE = "shktown:farming_sickle_e";
    static final String SCRAP = "shktown:recycling_scrap_metal";
    static final String BP_LOCKPICK = "shktown:blueprint_lockpick_old";
    static final String LOCKPICK = "shktown:crafting_lockpick_old";
    static final String STATION = "crafting_public";
    /** 기본 화면 배치의 도면 보호권 토글 칸 (WorkbenchLayout 기본값, workbench.yml에 gui 설정 없음). */
    static final int PROTECT_SLOT = 26;
    private static final NamespacedKey CHANCES = new NamespacedKey("shktown", "blueprint_chances");
    private static final String NONE = "(없음)";

    private CraftingPhases() {}

    static String run(Ctx c) throws Exception {
        var log0 = c.serverLog();
        resetBots(c, BOT);
        var p = c.join(BOT);

        c.scenario("CR-setup", REFS, () -> {
            boolean configOk = !log0.contains("crafting.yml 설정 오류") && !log0.contains("workbench.yml 설정 오류");
            boolean command = c.main(() -> Bukkit.getPluginCommand("제작") != null);
            var missing = new ArrayList<String>();
            for (var id : List.of(COPPER, LUMBER, HAMMER_E, HAMMER_D, PROTECT, BP_AXE, BP_PICKAXE, BP_ROD, BP_SICKLE,
                    AXE, PICKAXE, ROD, SICKLE, SCRAP, BP_LOCKPICK, LOCKPICK)) {
                if (!c.main(() -> Ctx.registered(id))) {
                    missing.add(id);
                }
            }
            c.clearInventory(p);
            c.console("shkpro grant " + p.name + " crafting " + Ctx.ADMIN_REASON);
            c.await(() -> owned(c, p, "crafting") == 1, T);
            c.console("shkpro equip " + p.name + " crafting " + Ctx.ADMIN_REASON);
            boolean equipped = c.await(() -> active(c, p, "crafting") == 1, T);
            c.check("CR-setup", REFS + ", LICENSE-REQ-013", configOk && command && missing.isEmpty() && equipped,
                    "설정 오류 없음=" + configOk + " /제작=" + command + " 미등록 CE=" + missing + " 장착=" + equipped
                            + " 등급=" + grade(c, p, "crafting"));
        });

        // 시작 전 확인: 등급이 다른 망치(D급)는 E급 망치를 대신하지 못하고, 도면이 없으면 시작하지 않는다. 둘 다 아무것도 차감하지 않는다.
        c.scenario("CR-start-blockers", "CRAFT-REQ-011, crafting.yml hammer·blueprint", () -> {
            c.clearInventory(p);
            c.give(p, COPPER, 3);
            c.give(p, LUMBER, 3);
            c.give(p, HAMMER_D, 1);
            c.give(p, BP_AXE, 1);
            c.setBalance(p, 1000);
            boolean opened = openHeadless(c, p, STATION);
            startRecipe(c, p, "axe_e");
            c.ticks(20);
            String hammerReason = wb(c, p, "reason");
            var hammerBlueprints = blueprints(c, p, BP_AXE);
            boolean hammerKept = c.count(p, HAMMER_D) == 1 && c.balance(p) == 1000;

            c.clearInventory(p);
            c.give(p, COPPER, 3);
            c.give(p, LUMBER, 3);
            c.give(p, HAMMER_E, 1);
            c.command(p, "작업대 시작", null, 300);
            c.ticks(20);
            String blueprintReason = wb(c, p, "reason");
            boolean nothingCharged = c.balance(p) == 1000 && c.count(p, HAMMER_E) == 1 && c.count(p, COPPER) == 3
                    && c.count(p, LUMBER) == 3 && wbInt(c, p, "produced") + wbInt(c, p, "failed") == 0;
            c.check("CR-start-blockers", "CRAFT-REQ-011", opened && hammerReason.equals("no_hammer")
                            && hammerBlueprints.equals(List.of("-x1")) && hammerKept && blueprintReason.equals("no_blueprint")
                            && nothingCharged,
                    "열림=" + opened + " D급 망치만=" + hammerReason + " 도면=" + hammerBlueprints + " 망치·잔액 유지=" + hammerKept
                            + " | 도면 없음=" + blueprintReason + " 차감 없음=" + nothingCharged + " 잔액=" + c.balance(p));
            c.command(p, "작업대 닫기", null, 300);
        });

        // 성공(axe_e 100%): 재료·망치·도면 1장 소모, 결과물 1개, 이용료 100(국고 입금 1건), XP 2. 망치가 없어 바로 멈춘다.
        c.scenario("CR-success", "CRAFT-REQ-014, crafting.yml axe_e", () -> {
            c.clearInventory(p);
            c.give(p, COPPER, 6);
            c.give(p, LUMBER, 6);
            c.give(p, HAMMER_E, 1);
            c.give(p, BP_AXE, 2);
            c.setBalance(p, 1000);
            long xp0 = xp(c, p, "crafting");
            long[] fee0 = treasury(c, p);
            boolean opened = openHeadless(c, p, STATION);
            startRecipe(c, p, "axe_e");
            boolean stopped = c.await(() -> wb(c, p, "state").equals("stopped"), 30_000);
            String reason = wb(c, p, "reason");
            boolean xpOk = c.await(() -> xp(c, p, "crafting") - xp0 == 2, 5_000);
            boolean feeOk = c.await(() -> treasuryDelta(c, p, fee0, 1, 100), 5_000);
            var bps = blueprints(c, p, BP_AXE);
            c.check("CR-success", "CRAFT-REQ-014", opened && stopped && reason.equals("no_hammer")
                            && wbInt(c, p, "produced") == 1 && wbInt(c, p, "failed") == 0 && c.count(p, AXE) == 1
                            && c.count(p, COPPER) == 3 && c.count(p, LUMBER) == 3 && c.count(p, HAMMER_E) == 0
                            && bps.equals(List.of("-x1")) && c.balance(p) == 900 && xpOk && feeOk,
                    "멈춤=" + stopped + "(" + reason + ") 성공=" + wb(c, p, "produced") + " 실패=" + wb(c, p, "failed")
                            + " 도끼=" + c.count(p, AXE) + " 구리=" + c.count(p, COPPER) + " 목재=" + c.count(p, LUMBER)
                            + " 망치=" + c.count(p, HAMMER_E) + " 도면=" + bps + " 잔액=" + c.balance(p)
                            + " xp+" + (xp(c, p, "crafting") - xp0) + " 국고=" + treasuryText(c, p, fee0));
            c.command(p, "작업대 닫기", null, 300);
        });

        // 실패 연속(pickaxe_e 0%, 재료 파괴·망치 소모 0%): 도면 2장(1장씩 따로 든다, 기회 3)에서 1장만 기회를 깎고, 남은 기회가 적은 도면부터
        // 쓴다(fewest-first). 3→2→1→파괴를 두 장 모두 거쳐 6주기 뒤 도면 없음으로 멈춘다. 재료·망치는 그대로, 이용료 600, XP 12.
        c.scenario("CR-lower-split", "CRAFT-REQ-014·017, blueprint.pick fewest-first", () -> {
            c.clearInventory(p);
            c.give(p, COPPER, 3);
            c.give(p, LUMBER, 3);
            c.give(p, HAMMER_E, 1);
            c.give(p, BP_PICKAXE, 2);
            c.setBalance(p, 10_000);
            long xp0 = xp(c, p, "crafting");
            long[] fee0 = treasury(c, p);
            openHeadless(c, p, STATION);
            List<String> trail;
            List<String> said;
            boolean stopped;
            try (var watch = new Trail(c, p, BP_PICKAXE)) {
                startRecipe(c, p, "pickaxe_e");
                stopped = c.await(() -> wb(c, p, "state").equals("stopped"), 40_000);
                c.ticks(4);
                trail = watch.states();
                said = notices(c.main(p::take));
            }
            String reason = wb(c, p, "reason");
            boolean xpOk = c.await(() -> xp(c, p, "crafting") - xp0 == 12, 5_000);
            boolean feeOk = c.await(() -> treasuryDelta(c, p, fee0, 6, 600), 5_000);
            var expectedTrail = List.of("-x1 -x1", "-x1 2x1", "-x1 1x1", "-x1", "2x1", "1x1", NONE);
            c.check("CR-lower-split", "CRAFT-REQ-014·017", stopped && reason.equals("no_blueprint")
                            && wbInt(c, p, "failed") == 6 && wbInt(c, p, "produced") == 0 && trail.equals(expectedTrail)
                            && said.equals(List.of("L2", "L1", "D", "L2", "L1", "D")) && c.count(p, HAMMER_E) == 1
                            && c.count(p, COPPER) == 3 && c.count(p, LUMBER) == 3 && c.count(p, PICKAXE) == 0
                            && c.balance(p) == 9_400 && xpOk && feeOk,
                    "멈춤=" + stopped + "(" + reason + ") 실패=" + wb(c, p, "failed") + " 도면 흐름=" + trail + " 안내=" + said
                            + " 망치=" + c.count(p, HAMMER_E) + " 구리=" + c.count(p, COPPER) + " 목재=" + c.count(p, LUMBER)
                            + " 잔액=" + c.balance(p) + " xp+" + (xp(c, p, "crafting") - xp0) + " 국고=" + treasuryText(c, p, fee0));
            c.command(p, "작업대 닫기", null, 300);
        });

        // 쌓인 도면(도면을 1개씩만 쌓게 바꾸기 전에 받은 묶음)의 공간 확인(QA C-5, Core d406ef5): 성공하면 결과물만, 실패하면 묶음에서 뗀 도면 1장만 받으므로 둘을 따로 확인한다.
        // 결과물(낡은 락픽 5개)이 기존 묶음에 들어가 빈칸이 필요 없을 때가 원래 결함 경로다: 빈칸 0개면 뗀 도면이 바닥에 떨어지는 대신
        // 시작 전에 공간 없음으로 거절하고 아무것도 차감하지 않는다. 빈칸 1개면 6주기를 다 돌고 바닥에 떨어진 도면이 없다.
        // 샌드박스에서 lockpick_old는 3급 해금·성공 0%·재료 파괴 0%·망치 소모 0% (run.ps1).
        c.scenario("CR-split-space", "QA C-5, CustomItems.canReceive", () -> {
            c.clearInventory(p);
            c.give(p, COPPER, 5);
            c.give(p, SCRAP, 15);
            c.give(p, HAMMER_D, 1);
            giveOldBundle(c, p, BP_LOCKPICK);
            c.give(p, LOCKPICK, 5);
            c.setBalance(p, 10_000);
            int filled = fillExcept(c, p, 0);
            long dropped0 = dropped(c, p, BP_LOCKPICK);
            boolean outputFits = c.main(() -> CustomItems.canReceive(p.player(), CustomItems.create(LOCKPICK, 5)));
            openHeadless(c, p, STATION);
            startRecipe(c, p, "lockpick_old");
            c.ticks(20);
            String refused = wb(c, p, "reason");
            var keptBps = blueprints(c, p, BP_LOCKPICK);
            boolean nothingCharged = c.balance(p) == 10_000 && wbInt(c, p, "failed") == 0 && keptBps.equals(List.of("-x2"))
                    && c.count(p, COPPER) == 5 && c.count(p, SCRAP) == 15 && c.count(p, HAMMER_D) == 1;

            c.run(() -> {
                var inv = p.player().getInventory();
                inv.setItem(inv.first(Material.DIRT), null);
            });
            boolean stopped;
            List<String> trail;
            try (var watch = new Trail(c, p, BP_LOCKPICK)) {
                c.command(p, "작업대 시작", null, 300);
                stopped = c.await(() -> wb(c, p, "state").equals("stopped") && wbInt(c, p, "failed") >= 1, 40_000);
                c.ticks(4);
                trail = watch.states();
            }
            String reason = wb(c, p, "reason");
            long drops = dropped(c, p, BP_LOCKPICK) - dropped0;
            int dirt = countType(c, p, Material.DIRT);
            c.check("CR-split-space", "QA C-5", outputFits && refused.equals("no_space") && nothingCharged && stopped
                            && reason.equals("no_blueprint") && wbInt(c, p, "failed") == 6
                            && trail.equals(List.of("-x2", "-x1 2x1", "-x1 1x1", "-x1", "2x1", "1x1", NONE))
                            && drops == 0 && dirt == 64 * (filled - 1) && c.count(p, LOCKPICK) == 5 && c.balance(p) == 9_400,
                    "결과물 기존 묶음에 들어감=" + outputFits + " | 빈칸 0개: " + refused + " 차감 없음=" + nothingCharged
                            + "(도면 " + keptBps + ") | 빈칸 1개: 멈춤=" + stopped + "(" + reason + ") 실패=" + wb(c, p, "failed")
                            + " 도면 흐름=" + trail + " 바닥 도면=" + drops + " 흙=" + dirt + "/" + 64 * (filled - 1)
                            + " 락픽=" + c.count(p, LOCKPICK) + " 잔액=" + c.balance(p));
            c.command(p, "작업대 닫기", null, 300);
            c.clearInventory(p);
        });

        // 결과물이 칸을 따로 차지할 때(pickaxe_e): 빈칸 1개면 결과물·뗀 도면 각각 들어가므로 시작한다(45923eb는 거절했다).
        // 첫 실패로 뗀 도면이 그 칸을 쓰면 다음 주기는 결과물 자리가 없어 공간 없음으로 멈춘다. 바닥에 떨어진 도면이 없다.
        c.scenario("CR-split-one-slot", "QA C-5, Core d406ef5", () -> {
            c.clearInventory(p);
            c.give(p, COPPER, 3);
            c.give(p, LUMBER, 3);
            c.give(p, HAMMER_E, 1);
            giveOldBundle(c, p, BP_PICKAXE);
            c.setBalance(p, 10_000);
            int filled = fillExcept(c, p, 1);
            long dropped0 = dropped(c, p, BP_PICKAXE);
            openHeadless(c, p, STATION);
            boolean stopped;
            List<String> trail;
            try (var watch = new Trail(c, p, BP_PICKAXE)) {
                startRecipe(c, p, "pickaxe_e");
                stopped = c.await(() -> wb(c, p, "state").equals("stopped") && wbInt(c, p, "failed") >= 1, 20_000);
                c.ticks(4);
                trail = watch.states();
            }
            String reason = wb(c, p, "reason");
            long drops = dropped(c, p, BP_PICKAXE) - dropped0;
            c.check("CR-split-one-slot", "QA C-5", stopped && reason.equals("no_space") && wbInt(c, p, "failed") == 1
                            && trail.equals(List.of("-x2", "-x1 2x1")) && drops == 0
                            && countType(c, p, Material.DIRT) == 64 * filled && c.balance(p) == 9_900,
                    "멈춤=" + stopped + "(" + reason + ") 실패=" + wb(c, p, "failed") + " 도면 흐름=" + trail + " 바닥 도면=" + drops
                            + " 흙=" + countType(c, p, Material.DIRT) + "/" + 64 * filled + " 잔액=" + c.balance(p));
            c.command(p, "작업대 닫기", null, 300);
            c.clearInventory(p);
        });

        // 실패 시 망치 소모(sickle_e 0%, 망치 소모 100%): 망치 2개로 2주기 → 망치 없음으로 멈춘다(망치 확인이 도면보다 먼저).
        // 도면은 3→2→1, 재료는 그대로, 이용료 200, XP 4.
        c.scenario("CR-hammer-fail", "crafting.yml hammer.failure-consume", () -> {
            c.clearInventory(p);
            c.give(p, COPPER, 3);
            c.give(p, LUMBER, 3);
            c.give(p, HAMMER_E, 2);
            c.give(p, BP_SICKLE, 1);
            c.setBalance(p, 10_000);
            long xp0 = xp(c, p, "crafting");
            openHeadless(c, p, STATION);
            List<String> trail;
            boolean stopped;
            try (var watch = new Trail(c, p, BP_SICKLE)) {
                startRecipe(c, p, "sickle_e");
                stopped = c.await(() -> wb(c, p, "state").equals("stopped"), 30_000);
                c.ticks(4);
                trail = watch.states();
            }
            String reason = wb(c, p, "reason");
            boolean xpOk = c.await(() -> xp(c, p, "crafting") - xp0 == 4, 5_000);
            c.check("CR-hammer-fail", "crafting.yml hammer.failure-consume", stopped && reason.equals("no_hammer")
                            && wbInt(c, p, "failed") == 2 && c.count(p, HAMMER_E) == 0
                            && trail.equals(List.of("-x1", "2x1", "1x1")) && c.count(p, COPPER) == 3
                            && c.count(p, LUMBER) == 3 && c.count(p, SICKLE) == 0 && c.balance(p) == 9_800 && xpOk,
                    "멈춤=" + stopped + "(" + reason + ") 실패=" + wb(c, p, "failed") + " 망치=" + c.count(p, HAMMER_E)
                            + " 도면 흐름=" + trail + " 구리=" + c.count(p, COPPER) + " 목재=" + c.count(p, LUMBER)
                            + " 잔액=" + c.balance(p) + " xp+" + (xp(c, p, "crafting") - xp0));
            c.command(p, "작업대 닫기", null, 300);
        });

        // 도면 보호권(rod_e 0%): 화면의 토글을 켜면 실패마다 보호권 1개를 쓰고 기회를 지킨다. 보호권이 떨어지면 보호권 없음으로 멈추고
        // 다시 시작해도 차감 없이 거절한다. 토글을 끄면 보통 실패처럼 기회가 줄어 3주기 뒤 도면 없음으로 멈춘다.
        c.scenario("CR-protect", "CRAFT-REQ-017, crafting.yml blueprint.protection-item", () -> {
            c.clearInventory(p);
            c.give(p, COPPER, 3);
            c.give(p, LUMBER, 3);
            c.give(p, HAMMER_E, 1);
            c.give(p, BP_ROD, 1);
            c.give(p, PROTECT, 2);
            c.setBalance(p, 10_000);
            long xp0 = xp(c, p, "crafting");
            c.console("shkworkbench open " + p.name + " " + STATION + " menu");
            boolean opened = c.await(() -> c.main(() -> topSize(p)) == 54, T);
            c.command(p, "작업대 레시피 rod_e", null, 300);
            boolean selected = c.await(() -> wb(c, p, "recipe").equals("rod_e"), 3_000);
            String offIcon = type(c, p, PROTECT_SLOT);
            click(c, p, PROTECT_SLOT, ClickType.LEFT, InventoryAction.PICKUP_ALL, -1);
            String onIcon = type(c, p, PROTECT_SLOT);
            boolean onSaid = Ctx.has(c.main(p::take), "보호권 1개로 도면 기회를 지킵니다");

            List<String> trail;
            List<String> said;
            boolean stopped;
            try (var watch = new Trail(c, p, BP_ROD)) {
                c.command(p, "작업대 시작", null, 300);
                stopped = c.await(() -> wb(c, p, "state").equals("stopped"), 30_000);
                c.ticks(4);
                trail = watch.states();
                said = notices(c.main(p::take));
            }
            String reason = wb(c, p, "reason");
            int failedProtected = wbInt(c, p, "failed");
            double afterProtected = c.balance(p);
            boolean protectedOk = stopped && reason.equals("no_protection") && failedProtected == 2
                    && c.count(p, PROTECT) == 0 && trail.equals(List.of("-x1")) && said.equals(List.of("P", "P"))
                    && afterProtected == 9_800 && c.count(p, HAMMER_E) == 1 && c.count(p, COPPER) == 3;

            // 보호권 없이 토글이 켜진 채 다시 시작: 시작 전 확인에서 거절, 차감 없음
            c.command(p, "작업대 시작", null, 300);
            c.ticks(20);
            String retryReason = wb(c, p, "reason");
            boolean retryRefused = retryReason.equals("no_protection") && wbInt(c, p, "failed") == 2 && c.balance(p) == 9_800;

            click(c, p, PROTECT_SLOT, ClickType.LEFT, InventoryAction.PICKUP_ALL, -1);
            String offAgain = type(c, p, PROTECT_SLOT);
            c.main(p::take);
            List<String> trailOff;
            List<String> saidOff;
            boolean stoppedOff;
            try (var watch = new Trail(c, p, BP_ROD)) {
                c.command(p, "작업대 시작", null, 300);
                stoppedOff = c.await(() -> wb(c, p, "state").equals("stopped") && wbInt(c, p, "failed") >= 5, 30_000);
                c.ticks(4);
                trailOff = watch.states();
                saidOff = notices(c.main(p::take));
            }
            String reasonOff = wb(c, p, "reason");
            boolean xpOk = c.await(() -> xp(c, p, "crafting") - xp0 == 10, 5_000);
            boolean offOk = stoppedOff && reasonOff.equals("no_blueprint") && wbInt(c, p, "failed") == 5
                    && trailOff.equals(List.of("-x1", "2x1", "1x1", NONE)) && saidOff.equals(List.of("L2", "L1", "D"))
                    && c.balance(p) == 9_500 && c.count(p, HAMMER_E) == 1 && c.count(p, COPPER) == 3 && c.count(p, ROD) == 0;
            boolean icons = offIcon.equals("GRAY_DYE") && onIcon.equals("TOTEM_OF_UNDYING") && offAgain.equals("GRAY_DYE");
            c.check("CR-protect", "CRAFT-REQ-017", opened && selected && icons && onSaid && protectedOk && retryRefused
                            && offOk && xpOk,
                    "화면=" + opened + " 선택=" + selected + " 토글 아이콘 " + offIcon + "→" + onIcon + "→" + offAgain
                            + " 켬 안내=" + onSaid + " | 보호: 멈춤=" + stopped + "(" + reason + ") 실패=" + failedProtected
                            + " 도면 흐름=" + trail + " 안내=" + said + " 잔액=" + afterProtected
                            + " | 재시작=" + retryReason + "(" + retryRefused + ") | 끔: 멈춤=" + stoppedOff + "(" + reasonOff
                            + ") 실패 누계=" + wb(c, p, "failed") + " 도면 흐름=" + trailOff + " 안내=" + saidOff
                            + " 잔액=" + c.balance(p) + " 보호권=" + c.count(p, PROTECT) + " 망치=" + c.count(p, HAMMER_E)
                            + " xp+" + (xp(c, p, "crafting") - xp0));
            c.run(() -> p.player().closeInventory());
            c.command(p, "작업대 닫기", null, 300);
            c.clearInventory(p);
        });
        return "stop";
    }

    /**
     * 인벤토리의 도면 묶음을 "기회x수량"으로 정렬해 돌려준다. 기회가 기록되지 않은 새 도면은 "-". 설명줄("남은 제작 기회 N회")이
     * 기회와 맞지 않거나(기록된 도면은 정확히 한 줄, 새 도면은 없어야 함) 두 줄 이상이면 끝에 "!"를 붙인다.
     */
    static List<String> blueprints(Ctx c, Bot bot, String id) {
        return c.main(() -> blueprints(bot.player(), id));
    }

    private static List<String> blueprints(Player player, String id) {
        var plain = PlainTextComponentSerializer.plainText();
        var out = new ArrayList<String>();
        for (var stack : player.getInventory().getStorageContents()) {
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            var key = CraftEngineItems.getCustomItemId(stack);
            if (key == null || !key.toString().equals(id)) {
                continue;
            }
            Integer chances = stack.getItemMeta().getPersistentDataContainer().get(CHANCES, PersistentDataType.INTEGER);
            List<Component> lore = stack.lore() == null ? List.of() : stack.lore();
            var lines = lore.stream().map(plain::serialize).filter(line -> line.contains("남은 제작 기회")).toList();
            boolean loreOk = chances == null ? lines.isEmpty()
                    : lines.size() == 1 && lines.getFirst().contains("남은 제작 기회 " + chances + "회");
            out.add((chances == null ? "-" : chances.toString()) + "x" + stack.getAmount() + (loreOk ? "" : "!"));
        }
        Collections.sort(out);
        return out;
    }

    /** 도면을 1개씩만 쌓게 바꾸기 전에 받은 2장 묶음: 아이템에 옛 최대 스택이 남아 있다. */
    private static void giveOldBundle(Ctx c, Bot p, String blueprint) {
        c.run(() -> {
            var bundle = Ctx.item(blueprint, 1);
            bundle.editMeta(meta -> meta.setMaxStackSize(64));
            bundle.setAmount(2);
            p.player().getInventory().addItem(bundle);
        });
    }

    /** 빈 저장 칸을 keep개만 남기고 흙 64개로 채운다. 채운 칸 수를 돌려준다. */
    private static int fillExcept(Ctx c, Bot bot, int keep) {
        return c.main(() -> {
            var inv = bot.player().getInventory();
            var contents = inv.getStorageContents();
            int empty = 0;
            for (var stack : contents) {
                if (stack == null || stack.isEmpty()) {
                    empty++;
                }
            }
            int filled = 0;
            for (int slot = 0; slot < contents.length && filled < empty - keep; slot++) {
                if (contents[slot] == null || contents[slot].isEmpty()) {
                    inv.setItem(slot, new ItemStack(Material.DIRT, 64));
                    filled++;
                }
            }
            return filled;
        });
    }

    /** 보관 칸에 있는 이 바닐라 재질의 총 수량. */
    private static int countType(Ctx c, Bot bot, Material type) {
        return c.main(() -> {
            int total = 0;
            for (var stack : bot.player().getInventory().getStorageContents()) {
                if (stack != null && stack.getType() == type) {
                    total += stack.getAmount();
                }
            }
            return total;
        });
    }

    /** 봇 주변(16칸)에 떨어진 아이템 중 이 CE 아이템의 수량. */
    private static long dropped(Ctx c, Bot bot, String id) {
        return c.main(() -> bot.player().getWorld()
                .getNearbyEntitiesByType(Item.class, bot.player().getLocation(), 16).stream()
                .map(Item::getItemStack)
                .filter(stack -> {
                    var key = CraftEngineItems.getCustomItemId(stack);
                    return key != null && key.toString().equals(id);
                })
                .mapToLong(ItemStack::getAmount).sum());
    }

    /** 도면 안내 문구만 순서대로 줄인다: 기회 감소 L(남은 기회), 파괴 D, 보호 P. */
    private static List<String> notices(List<String> lines) {
        var out = new ArrayList<String>();
        for (var line : lines) {
            if (line.contains("도면 기회를 지켰습니다")) {
                out.add("P");
            } else if (line.contains("도면 기회를 다 써 파괴됐습니다")) {
                out.add("D");
            } else if (line.contains("도면 기회가")) {
                var m = java.util.regex.Pattern.compile("도면 기회가 (\\d+)회 남았").matcher(line);
                out.add(m.find() ? "L" + m.group(1) : "L?");
            }
        }
        return out;
    }

    /** 이 봇의 작업대 이용료 국고 입금 {건수, 합계}. */
    private static long[] treasury(Ctx c, Bot bot) {
        String where = " FROM treasury_entries WHERE account_id = 'treasury' AND ref_key LIKE ?";
        String ref = "workbench:" + bot.id + ":%";
        return new long[] {c.coreScalar("SELECT COUNT(*)" + where, ref),
                c.coreScalar("SELECT COALESCE(SUM(delta), 0)" + where, ref)};
    }

    private static boolean treasuryDelta(Ctx c, Bot bot, long[] before, long entries, long amount) {
        long[] now = treasury(c, bot);
        return now[0] - before[0] == entries && now[1] - before[1] == amount;
    }

    private static String treasuryText(Ctx c, Bot bot, long[] before) {
        long[] now = treasury(c, bot);
        return "+" + (now[0] - before[0]) + "건/+" + (now[1] - before[1]);
    }

    /**
     * 매 틱 도면 상태를 보고 바뀔 때마다 남긴다. 한 주기의 도면 처리(떼어 내기·돌려주기 포함)는 한 틱 안에서 끝나고 주기 사이는
     * 1초라, 주기마다 상태가 하나씩 잡힌다. 빈 상태는 "(없음)".
     */
    static final class Trail implements AutoCloseable {
        private final Ctx c;
        private final List<String> states = new CopyOnWriteArrayList<>();
        private final BukkitTask task;

        Trail(Ctx c, Bot bot, String id) {
            this.c = c;
            this.task = c.main(() -> Bukkit.getScheduler().runTaskTimer(c.plugin, () -> {
                var list = blueprints(bot.player(), id);
                var now = list.isEmpty() ? NONE : String.join(" ", list);
                if (states.isEmpty() || !states.getLast().equals(now)) {
                    states.add(now);
                }
            }, 0L, 1L));
            c.ticks(2);
        }

        List<String> states() {
            return List.copyOf(states);
        }

        @Override
        public void close() {
            c.run(task::cancel);
        }
    }
}
