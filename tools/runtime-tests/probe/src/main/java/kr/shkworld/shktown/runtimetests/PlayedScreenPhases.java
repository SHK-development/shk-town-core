package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.BenchPlacePhases.worker;
import static kr.shkworld.shktown.runtimetests.HealthPhases.ph;
import static kr.shkworld.shktown.runtimetests.Phases.T;
import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.wb;
import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.wbInt;
import static kr.shkworld.shktown.runtimetests.WorkbenchScenePhases.pressAt;
import static kr.shkworld.shktown.runtimetests.WorkbenchScenePhases.spotNow;

import de.flyingfinger.glyphwork.api.Glyphwork;
import de.flyingfinger.glyphwork.api.Label;
import de.flyingfinger.glyphwork.api.View;
import org.bukkit.Material;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 프리알파 재검증에서 화면의 단추와 글로만 볼 수 있는 항목. 실제 Glyphwork 화면을 열어 단추를 누르고 화면에 보이는 글을 읽는다.
 * 자리는 서버 저장소 메뉴의 hitbox x·y다. {@link #run}은 {@code workbench-scene} 단계에서, 나머지는 그 콘텐츠의 단계에서 돈다.
 */
final class PlayedScreenPhases {
    private static final String PERCH = "shktown:fishing_perch";
    private static final String WATER = "shktown:facility_water";
    private static final String CARROT = "shktown:farming_carrot";
    private static final String COAL = "shktown:mining_coal";
    private static final String BATTERY = "shktown:recycling_battery";
    /** 폰 안내 글이 사라지는 시간(6초)보다 길게. 안내가 떠 있는 동안에는 그 자리의 단추가 없다. */
    private static final int NOTICE_TICKS = 170;

    private PlayedScreenPhases() {
    }

    static void run(Ctx c) {
        c.scenario("PS-pawn-reopen", "다시 열기 (PM 2026-12-25)", () -> pawnReopen(c));
        c.scenario("PS-ems-reopen", "다시 열기 (PM 2026-12-25)", () -> emsReopen(c));
        c.scenario("PS-bank", "프리알파 재검증 40", () -> bank(c));
        c.scenario("PS-typed-transfer", "송금 화면의 금액 칸 (QA 2026-12-25)", () -> typedTransfer(c));
        c.scenario("PS-cook-leave", "목록을 보는 중의 접속 끊김과 기절 (QA 2026-12-25)", () -> cookLeave(c));
        c.scenario("PS-contacts", "프리알파 재검증 10", () -> contacts(c));
        c.scenario("PS-commas", "프리알파 재검증 48·52·60", () -> commas(c));
        c.scenario("PS-stove", "프리알파 재검증 73", () -> stove(c));
        c.scenario("PS-kiosk", "프리알파 재검증 14", () -> kiosk(c));
        c.scenario("PS-font", "프리알파 재검증 8", () -> font(c));
    }

    // ---- 화면 읽기 ----

    /** 지금 화면에 보이는 글. */
    static List<String> texts(Ctx c, Bot p) {
        return c.main(() -> {
            var scene = Glyphwork.get().openScene(p.player());
            if (scene == null) {
                return List.<String>of();
            }
            var view = view(p);
            return scene.elements().stream().filter(Label.class::isInstance).map(Label.class::cast)
                    .filter(label -> label.visible() == null || label.visible().test(view))
                    .map(label -> String.valueOf(label.text().apply(view))).filter(text -> !text.isBlank()).toList();
        });
    }

    /** Glyphwork가 그 사람에게 화면을 그릴 때 쓰는 것과 같은 값(메뉴 변수 포함). */
    private static View view(Bot p) throws ReflectiveOperationException {
        var service = Glyphwork.get();
        var sessions = service.getClass().getDeclaredField("sessions");
        sessions.setAccessible(true);
        var session = ((Map<?, ?>) sessions.get(service)).get(p.id);
        for (var type : service.getClass().getDeclaredClasses()) {
            if (type.getSimpleName().equals("ViewImpl")) {
                var maker = type.getDeclaredConstructors()[0];
                maker.setAccessible(true);
                return (View) maker.newInstance(service, p.player(), session, service.openScene(p.player()));
            }
        }
        throw new NoSuchFieldException("ViewImpl");
    }

    static String screen(Ctx c, Bot p) {
        return c.main(() -> {
            var scene = Glyphwork.get().openScene(p.player());
            return scene == null ? "" : scene.id();
        });
    }

    static void open(Ctx c, Bot p, String menu) {
        c.console("shkui open " + menu + " " + p.name);
        c.await(() -> Glyphwork.get().openScene(p.player()) != null, T);
        c.ticks(10);
    }

    static void leave(Ctx c, Bot p) {
        c.run(p::escape);
        c.await(() -> Glyphwork.get().openScene(p.player()) == null, 3_000);
        c.ticks(20);
    }

    static boolean has(List<String> texts, String part) {
        return texts.stream().anyMatch(text -> text.contains(part));
    }

    /** 자리가 생길 때까지 기다렸다가 누른다. */
    static void tap(Ctx c, Bot p, int x, int y) {
        c.await(() -> spotNow(c, p, x, y), T);
        pressAt(c, p, x, y);
    }

    // ---- workbench-scene 단계 ----

    /** 다른 탭이나 모두 팔기 확인에서 ESC로 닫아도, 다시 열면 판매 탭의 처음 모습이고 한 개 팔기가 된다. */
    private static void pawnReopen(Ctx c) {
        var p = c.join("ps_pawn");
        c.clearInventory(p);
        c.give(p, BATTERY, 3);
        c.setBalance(p, 0);
        var wrong = new ArrayList<String>();
        for (int[] tab : new int[][] {{67, 28}, {125, 28}, {183, 28}}) {
            openPawn(c, p);
            tap(c, p, tab[0], tab[1]);
            boolean moved = spotNow(c, p, 9, 28) && !spotNow(c, p, tab[0], tab[1]);
            leave(c, p);
            openPawn(c, p);
            if (!moved || spotNow(c, p, 9, 28) || !spotNow(c, p, tab[0], tab[1])) {
                wrong.add("탭 " + tab[0]);
            }
            leave(c, p);
        }
        openPawn(c, p);
        var state = ph(c, p.id, "pawn_state");
        tap(c, p, 216, 48);
        tap(c, p, 94, 76);
        boolean asks = spotNow(c, p, 38, 82);
        leave(c, p);
        openPawn(c, p);
        boolean first = spotNow(c, p, 216, 48) && !spotNow(c, p, 192, 48) && !spotNow(c, p, 38, 82) && spotNow(c, p, 94, 76);
        boolean kept = c.count(p, BATTERY) == 3 && c.balance(p) == 0;
        pressAt(c, p, 94, 76);
        boolean sold = c.await(() -> c.count(p, BATTERY) == 2, T);
        c.ticks(20);
        double money = c.balance(p);
        c.check("PS-pawn-reopen", "전당포: 다른 탭과 모두 팔기 확인에서 ESC 뒤 다시 열면 처음 화면이고 한 개만 팔린다",
                wrong.isEmpty() && asks && first && kept && sold && money > 0,
                "영업=" + state + " 탭 어긋남=" + wrong + " 모두 팔기 확인이 뜸=" + asks + " 다시 열면 처음=" + first + " 닫을 때 안 팔림=" + kept
                        + " 한 개 팔림=" + sold + "(" + money + "원)");
        leave(c, p);
    }

    /** NPC처럼 연다. 화면만 열면 판매 명령이 거절된다. */
    private static void openPawn(Ctx c, Bot p) {
        c.console("shkpawn open " + p.name);
        c.await(() -> Glyphwork.get().openScene(p.player()) != null, T);
        c.ticks(10);
    }

    /** 거절 확인에서 ESC로 닫아도, 다시 열면 수락과 거절이 처음처럼 보이고 거절하면 환불된다. */
    private static void emsReopen(Ctx c) {
        var medic = MedicalPhases.medicOnDuty(c);
        var target = MedicalPhases.fainted(c, "ps_faint", 100_000);
        var reporter = c.join("ps_reporter");
        boolean reported = MedicalPhases.report(c, reporter, target);
        c.await(() -> ph(c, medic.id, "ems_case_1_state").equals("open"), T);
        open(c, medic, "shk-ems-cases");
        tap(c, medic, 204, 46);
        boolean asks = spotNow(c, medic, 152, 54) && !spotNow(c, medic, 168, 46);
        leave(c, medic);
        open(c, medic, "shk-ems-cases");
        boolean first = spotNow(c, medic, 168, 46) && spotNow(c, medic, 204, 46) && !spotNow(c, medic, 152, 54);
        double paid = c.balance(target);
        tap(c, medic, 204, 46);
        tap(c, medic, 152, 54);
        boolean refunded = c.await(() -> c.balance(target) == 100_000, T);
        c.ticks(20);
        boolean gone = !spotNow(c, medic, 168, 46);
        c.check("PS-ems-reopen", "119 접수: 거절 확인에서 ESC 뒤 다시 열면 수락과 거절이 보이고, 거절 단추로 환불된다",
                reported && asks && first && paid < 100_000 && refunded && gone,
                "신고=" + reported + " 거절 확인이 뜸=" + asks + " 다시 열면 처음=" + first + " 낸 뒤 잔액=" + paid + " 환불=" + refunded
                        + " 접수가 사라짐=" + gone);
        leave(c, medic);
        c.run(target::quit);
    }

    /** 은행 첫 화면은 최근 입출금 세 건, 전체 보기는 나머지를 쪽으로 보여 준다. */
    private static void bank(Ctx c) {
        var p = c.join("ps_bank");
        var other = c.join("ps_bank2");
        c.setBalance(p, 1_000_000);
        c.setBalance(other, 0);
        for (int amount : new int[] {11_000, 12_000, 13_000, 14_000, 15_000}) {
            c.commandAny(p, "송금 " + other.name + " " + amount, T, "원");
            double before = c.balance(p);
            c.command(p, "송금 확인", null, 300);
            c.await(() -> c.balance(p) < before, T);
            c.sleep(1_200);
        }
        c.ticks(NOTICE_TICKS);
        open(c, p, "shk-phone");
        tap(c, p, 44, 49);
        c.ticks(20);
        var first = texts(c, p);
        boolean three = has(first, "15,000") && has(first, "14,000") && has(first, "13,000") && !has(first, "12,000");
        tap(c, p, 84, 176);
        var all = texts(c, p);
        tap(c, p, 108, 172);
        var next = texts(c, p);
        c.check("PS-bank", "은행 첫 화면에 내역 세 건, 전체 보기 단추로 나머지", three && has(all, "거래 내역") && has(all, "15,000") && has(next, "12,000")
                && has(next, "11,000"), "첫 화면=" + first + " 전체 보기=" + all + " 다음=" + next);
        leave(c, p);
    }

    /** 휴대폰 송금 화면의 금액 칸에 쉼표가 든 금액을 적어 보낸다. 잘못 적은 금액은 확인 단추가 나오지 않는다. */
    private static void typedTransfer(Ctx c) {
        var p = c.join("ps_typed");
        var other = c.join("ps_typed2");
        c.setBalance(p, 100_000);
        c.setBalance(other, 0);
        c.commandAny(p, "연락처 추가 " + other.name, T, "추가");
        c.ticks(NOTICE_TICKS);
        open(c, p, "shk-phone");
        tap(c, p, 44, 49);
        tap(c, p, 12, 176);
        tap(c, p, 56, 68);
        tap(c, p, 12, 90);
        boolean asked = typeAmount(c, p, "12,50");
        c.ticks(NOTICE_TICKS);
        var refused = ph(c, p.id, "bank_pending_to");
        tap(c, p, 12, 160);
        tap(c, p, 12, 90);
        asked &= typeAmount(c, p, "12,500");
        boolean waiting = c.await(() -> ph(c, p.id, "bank_pending_to").equals(other.name), T);
        c.ticks(NOTICE_TICKS);
        var confirm = texts(c, p);
        tap(c, p, 76, 160);
        boolean sent = c.await(() -> c.balance(other) == 12_500, T);
        c.ticks(20);
        c.check("PS-typed-transfer", "금액 칸에 적은 12,500원을 보내고, 12,50은 받지 않는다", asked && refused.isEmpty() && waiting && sent
                && c.balance(p) <= 87_500, "입력 창=" + asked + " 12,50을 적은 뒤 받는 사람=[" + refused + "] 확인 화면=" + confirm + " 받은 돈="
                + c.balance(other) + " 남은 돈=" + c.balance(p));
        leave(c, p);
    }

    private static boolean typeAmount(Ctx c, Bot p, String amount) {
        int before = p.dialogs;
        tap(c, p, 12, 148);
        boolean shown = c.await(() -> p.dialogs > before && p.dialogOpen(), T);
        c.ticks(5);
        c.run(() -> p.answer(amount));
        c.ticks(20);
        return shown;
    }

    /** 재료를 올린 채 레시피 목록을 보다가 접속이 끊기거나 죽어도 재료가 늘거나 줄지 않는다. */
    private static void cookLeave(Ctx c) {
        var cook = worker(c, "ps_leave", "cooking");
        c.ticks(20);
        c.clearInventory(cook);
        fillThenList(c, cook);
        int onBench = c.count(cook, CARROT);
        c.run(cook::quit);
        c.sleep(1_500);
        var back = c.join(cook.name);
        c.ticks(40);
        int carrots = c.count(back, CARROT), coal = c.count(back, COAL);

        c.clearInventory(back);
        fillThenList(c, back);
        var at = c.main(() -> back.player().getLocation());
        // 서버는 마인크래프트 사망을 막고 기절로 바꾼다
        c.console("shkvitals set " + back.name + " health 5");
        c.ticks(5);
        HealthPhases.hit(c, back.id, 2, null);
        boolean fainted = c.await(() -> HealthPhases.ph(c, back.id, "health_fainted").equals("true"), 5_000);
        boolean closed = c.await(() -> wb(c, back, "state").equals("closed"), T);
        c.ticks(20);
        int afterDeath = c.count(back, CARROT) + dropped(c, at, CARROT), coalAfterDeath = c.count(back, COAL) + dropped(c, at, COAL);
        c.check("PS-cook-leave", "조리대 목록을 보는 중 접속이 끊기거나 기절해도 올린 재료가 그대로다", onBench == 3 && carrots == 4 && coal == 4 && fainted && closed
                && afterDeath == 4 && coalAfterDeath == 4, "올린 뒤 가방의 당근=" + onBench + " 다시 접속한 뒤 당근·석탄=" + carrots + "/" + coal
                + " 기절=" + fainted + " 기절한 뒤 가방과 바닥의 당근·석탄=" + afterDeath + "/" + coalAfterDeath + " 작업대 닫힘=" + closed);
    }

    /** 당근과 석탄을 네 개씩 갖고 구운 당근 한 회분을 팬에 올린 뒤 목록을 다시 연다. */
    private static void fillThenList(Ctx c, Bot cook) {
        c.give(cook, CARROT, 4);
        c.give(cook, COAL, 4);
        c.run(cook::take);
        c.console("shkworkbench open " + cook.name + " cooking_pan");
        if (!c.await(() -> wb(c, cook, "station").equals("cooking_pan") && cook.player().getOpenInventory().getTopInventory().getSize() == 36, T)) {
            throw new IllegalStateException("조리대가 열리지 않음: 안내=" + c.main(cook::take));
        }
        BenchScreenPhases.openList(c, cook);
        tap(c, cook, 168, 26);
        c.ticks(10);
        tap(c, cook, 8, 44); // 가능 목록의 첫 줄은 구운 당근뿐이다
        c.await(() -> c.count(cook, CARROT) == 3, T);
        BenchScreenPhases.openList(c, cook);
    }

    private static int dropped(Ctx c, org.bukkit.Location at, String id) {
        return c.main(() -> at.getNearbyEntitiesByType(org.bukkit.entity.Item.class, 10).stream().map(org.bukkit.entity.Item::getItemStack)
                .filter(item -> id.equals(String.valueOf(net.momirealms.craftengine.bukkit.api.CraftEngineItems.getCustomItemId(item))))
                .mapToInt(ItemStack::getAmount).sum());
    }

    private static void contacts(Ctx c) {
        var p = c.join("ps_friend");
        var other = c.join("ps_friend2");
        c.commandAny(p, "연락처 추가 " + other.name, T, "추가");
        c.ticks(NOTICE_TICKS);
        open(c, p, "shk-phone");
        tap(c, p, 76, 49);
        tap(c, p, 12, 104);
        tap(c, p, 12, 118);
        boolean blocked = c.await(() -> ph(c, p.id, "phone_blocked_count").equals("1"), T);
        c.ticks(NOTICE_TICKS);
        tap(c, p, 48, 84);
        var list = texts(c, p);
        tap(c, p, 116, 56);
        boolean freed = c.await(() -> ph(c, p.id, "phone_blocked_count").equals("0"), T);
        c.check("PS-contacts", "연락처 앱의 단추로 차단하고 차단 목록에서 해제한다", blocked && has(list, other.name) && freed,
                "차단=" + blocked + " 차단 목록=" + list + " 해제=" + freed);
        leave(c, p);
    }

    /** 경험치 1,000과 전문 슬롯 1,500 CD는 수첩 화면에서, 창고 확장 1,200 CD는 확장 창의 설명에서 읽는다. */
    private static void commas(Ctx c) {
        var p = c.join("ps_comma");
        c.console("shklicense give " + p.name + " woodcutting " + Ctx.ADMIN_REASON);
        c.ticks(20);
        c.console("shklicense xp " + p.name + " woodcutting 1000 " + Ctx.ADMIN_REASON);
        c.await(() -> ph(c, p.id, "status_woodcutting_xp_now").contains("000"), T);
        c.ticks(NOTICE_TICKS);
        open(c, p, "shk-phone-notebook");
        if (spotNow(c, p, 12, 49)) {
            pressAt(c, p, 12, 49);
        }
        c.ticks(20);
        var life = texts(c, p);
        tap(c, p, 102, 28);
        c.ticks(20);
        var pro = texts(c, p);
        leave(c, p);

        c.console("shkstorage grant " + p.name + " plaza 1 " + Ctx.ADMIN_REASON);
        c.ticks(40);
        c.console("shkstorage expand " + p.name + " plaza");
        c.await(() -> p.player().getOpenInventory().getTopInventory().getHolder() instanceof InventoryHolder holder
                && holder.getClass().getName().contains("shktown"), T);
        c.ticks(20);
        var keeper = lore(c, p);
        c.check("PS-commas", "화면 글의 1,000과 1,500 CD와 1,200 CD", life.stream().anyMatch(text -> text.equals("1,000")) && has(pro, "1,500 CD")
                && has(keeper, "1,200 CD"), "생활=" + life + " 전문=" + pro + " 창고=" + keeper);
        c.run(() -> p.player().closeInventory());
    }

    private static List<String> lore(Ctx c, Bot p) {
        return c.main(() -> {
            var lines = new ArrayList<String>();
            for (ItemStack item : p.player().getOpenInventory().getTopInventory().getContents()) {
                if (item != null && !item.isEmpty()) {
                    lines.add(plain(item.effectiveName()));
                    if (item.lore() != null) {
                        item.lore().forEach(line -> lines.add(plain(line)));
                    }
                }
            }
            return lines;
        });
    }

    private static String plain(net.kyori.adventure.text.Component text) {
        return net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(text);
    }

    /** 스토브의 레시피 목록에서 닭고기 덮밥 정식을 골라 재료가 보이는지 본다. */
    private static void stove(Ctx c) {
        var cook = worker(c, "ps_stove", "cooking");
        c.console("shkpro grade " + cook.name + " cooking grade_2 " + Ctx.ADMIN_REASON);
        c.ticks(20);
        c.console("shkworkbench open " + cook.name + " cooking_stove");
        c.await(() -> wb(c, cook, "station").equals("cooking_stove"), T);
        boolean listed = BenchScreenPhases.openList(c, cook);
        int row = 0;
        for (int page = 1; page <= Math.max(1, wbInt(c, cook, "pages")); page++) {
            for (int i = 1; i <= 6 && row == 0; i++) {
                row = wb(c, cook, "list_" + i + "_id").equals("chicken_rice_bowl_set") ? i : 0;
            }
            if (row > 0 || !spotNow(c, cook, 160, 190)) {
                break;
            }
            pressAt(c, cook, 160, 190);
        }
        var name = wb(c, cook, "list_" + row + "_name");
        var note = wb(c, cook, "list_" + row + "_note");
        var shown = texts(c, cook);
        // 목록에서 고르면 조리대로 돌아가 재료 칸 위에 필요한 재료가 놓인다
        if (row > 0) {
            pressAt(c, cook, 8, 20 + 24 * row);
        }
        c.await(() -> cook.player().getOpenInventory().getTopInventory().getSize() == 36, 3_000);
        c.ticks(10);
        var guide = lore(c, cook);
        c.check("PS-stove", "스토브 레시피 목록에 닭고기 덮밥 정식이 있고, 고르면 재료가 보인다", listed && row > 0 && has(shown, name)
                && guide.contains("닭고기 덮밥") && guide.contains("찐호박") && has(guide, "그릇"),
                "줄=" + row + " 이름=" + name + " 설명=" + note + " 화면=" + shown + " 고른 뒤 조리대=" + guide);
        c.command(cook, "작업대 닫기", null, 300);
        c.run(() -> cook.player().closeInventory());
    }

    /** 가격 면제가 꺼진 운영진(25565와 같은 상태)과 일반 유저는 화면에서 생수를 산다. 면제가 켜진 사람에게는 이유가 창 안에 보인다. */
    private static void kiosk(Ctx c) {
        var user = c.join("ps_kiosk");
        var staff = c.join("ps_kiosk_op", "shktown.admin", "shktown.market.command", "ultimateshop.menu.*");
        var free = c.join("ps_kiosk_free", "ultimateshop.bypassprice");
        var user1 = water(c, user, 100_000);
        var staff1 = water(c, staff, 100_000);
        var free1 = water(c, free, 100_000);
        var poor = water(c, user, 499);
        c.check("PS-kiosk", "편의점 화면에서 생수 구매", user1.bought() && user1.paid() > 0 && staff1.bought() && staff1.paid() == user1.paid()
                        && !free1.bought() && free1.paid() == 0 && has(free1.texts(), "가격 면제")
                        && !poor.bought() && poor.paid() == 0 && has(poor.texts(), "잔액 부족") && !poor.chat(),
                "일반 유저=" + user1 + " 운영진=" + staff1 + " 가격 면제가 켜진 사람=" + free1 + " 1원 모자란 사람=" + poor);
    }

    private record Bought(boolean bought, double paid, List<String> texts, boolean chat) {
    }

    private static Bought water(Ctx c, Bot p, int balance) {
        c.clearInventory(p);
        c.setBalance(p, balance);
        c.console("glyphwork menu shk-kiosk-shop " + p.name);
        c.await(() -> Glyphwork.get().openScene(p.player()) != null, T);
        c.ticks(10);
        tap(c, p, 88, 48);
        c.ticks(5);
        int before = c.count(p, WATER);
        if (!spotNow(c, p, 8, 98)) {
            pressAt(c, p, 208, 60);
        }
        c.run(p.chat::clear);
        boolean offered = c.await(() -> spotNow(c, p, 8, 98), 3_000);
        if (offered) {
            pressAt(c, p, 8, 98);
        }
        c.ticks(30);
        var texts = texts(c, p);
        boolean chat = c.main(() -> p.chat.stream().anyMatch(line -> line.contains("구매")));
        var result = new Bought(c.count(p, WATER) == before + 1, balance - c.balance(p), texts, chat);
        leave(c, p);
        return result;
    }

    /** 글꼴이 하나인 알파 설정에서 /글꼴 창에 갈무리가 없다. */
    private static void font(Ctx c) {
        var p = c.join("ps_font");
        c.run(p::take);
        c.run(() -> p.player().performCommand("글꼴"));
        c.ticks(30);
        var lines = lore(c, p);
        var said = c.main(p::take);
        c.run(() -> p.player().closeInventory());
        var asked = c.commandAny(p, "글꼴 galmuri", T, "글꼴", "없");
        c.check("PS-font", "/글꼴 창과 안내에 갈무리가 없고, 이름을 적어도 바뀌지 않는다", !lines.isEmpty() && !has(lines, "갈무리") && !has(said, "갈무리")
                        && !ph(c, p.id, "ui_font").equals("galmuri"),
                "창=" + lines + " 안내=" + said + " 이름을 적으면=" + asked + " 글꼴=" + ph(c, p.id, "ui_font"));
    }

    // ---- 그 콘텐츠의 단계 ----

    /** fishing: 잡은 농어를 상점 화면에서 팔고 시세 그래프를 연다. */
    static void fishSale(Ctx c) {
        var p = c.join("ps_angler");
        c.clearInventory(p);
        c.give(p, PERCH, 3);
        c.setBalance(p, 0);
        c.console("glyphwork menu shk-fishing-shop " + p.name);
        tap(c, p, 61, 68);
        boolean graph = c.await(() -> spotNow(c, p, 52, 48), T);
        tap(c, p, 8, 20);
        tap(c, p, 8, 64);
        c.await(() -> spotNow(c, p, 128, 114), T);
        boolean offered = spotNow(c, p, 128, 114);
        if (offered) {
            pressAt(c, p, 128, 114);
        }
        boolean one = c.await(() -> c.count(p, PERCH) == 2, T);
        c.ticks(20);
        double money = c.balance(p);
        var after = texts(c, p);
        tap(c, p, 8, 140);
        boolean all = c.await(() -> c.count(p, PERCH) == 0, T);
        c.ticks(20);
        c.check("PS-fish-sale", "낚시 상점: 농어 1개 팔기, 모두 팔기, 시세 그래프 단추", graph && one && money > 0 && all && c.balance(p) == money * 3
                && has(after, "판매 완료"), "그래프=" + graph + " 팔기 단추=" + offered + " 1개=" + one + "(" + money + "원) 모두=" + all + "(합계 "
                + c.balance(p) + "원) 화면=" + after);
        leave(c, p);
    }

    /** fishing: 납품 단추로 농어를 납품한 뒤 화면에 다시 되는 때가 나온다. */
    static void deliveryReset(Ctx c, Bot p) {
        c.clearInventory(p);
        c.give(p, PERCH, 30);
        c.setBalance(p, 0);
        c.console("glyphwork menu shk-fishing-delivery " + p.name);
        tap(c, p, 16, 144);
        tap(c, p, 128, 120);
        boolean paid = c.await(() -> c.balance(p) == 15_000, T);
        c.ticks(NOTICE_TICKS);
        var detail = texts(c, p);
        tap(c, p, 8, 120);
        var list = texts(c, p);
        c.check("PS-delivery-reset", "납품 뒤 상세와 목록에 다시 되는 때가 보인다", paid && c.count(p, PERCH) == 0 && has(detail, "에 다시")
                && has(list, "에 다시") && list.stream().noneMatch(text -> text.startsWith("에 다시")), "납품=" + paid + " 상세=" + detail + " 목록=" + list);
        leave(c, p);
    }

    /** farming: 라이센스를 산 사람은 자격 화면의 단추로 승급 조건이 있는 화면을 연다. */
    static void farmingPromotion(Ctx c, Bot p) {
        c.console("glyphwork menu shk-license-farming " + p.name);
        var license = texts(c, p);
        tap(c, p, 8, 152);
        c.ticks(20);
        var screen = screen(c, p);
        var hub = texts(c, p);
        c.check("PS-farming-promotion", "농사 라이센스를 산 직후 자격 화면과 승급 화면이 열린다", screen.startsWith("menu:shk-hub-farming") && has(hub, "2,500")
                && !has(hub, "미보유") && !has(license, "미보유"), "자격 화면=" + license + " 다음 화면=" + screen + " " + hub);
        leave(c, p);
    }
}
