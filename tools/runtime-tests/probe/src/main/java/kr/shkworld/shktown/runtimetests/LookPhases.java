package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.EquipmentPhases.click;
import static kr.shkworld.shktown.runtimetests.EquipmentPhases.die;
import static kr.shkworld.shktown.runtimetests.EquipmentPhases.hold;
import static kr.shkworld.shktown.runtimetests.EquipmentPhases.max;
import static kr.shkworld.shktown.runtimetests.EquipmentPhases.titleNow;
import static kr.shkworld.shktown.runtimetests.Phases.T;

import java.util.List;
import org.bukkit.GameMode;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;

/** 외형 장비창 (core/equipment.md 1.2). 다른 플레이어에게 보내는 모습은 /shkequip show로 확인하고, 실제 그림은 클라이언트로 본다. */
final class LookPhases {
    private static final String REFS = "equipment.md EQUIP-REQ-010~015";
    private static final String BOT = "lookbot";
    private static final String CHIEF = "lookchief";
    /** 상의, 그림 shirt */
    private static final String SHIRT = EquipmentPhases.SHIRT;
    /** 눈+코+입, 최대 체력 +5, 그림 mask */
    private static final String MASK = EquipmentPhases.MASK;
    private static final String RING = EquipmentPhases.RING;
    private static final int UNLOCK = 50;
    /** 소지품 첫 칸(핫바 0번)의 화면 전체 칸 번호. 54칸 상자 + 소지품 27칸 뒤 */
    private static final int HAND = 81;

    private LookPhases() {}

    static String run(Ctx c) {
        if (c.phase.equals("after-look")) {
            afterRestart(c);
            return "stop";
        }
        var p = join(c);
        c.run(() -> p.player().setGameMode(GameMode.SURVIVAL));
        locked(c, p);
        unlock(c, p);
        put(c, p);
        duty(c, p);
        rejoin(c, p);
        return "stop";
    }

    private static Bot join(Ctx c) {
        return EquipmentPhases.join(c, BOT);
    }

    private static List<String> show(Ctx c, Bot p) {
        c.ticks(3); // 보이는 모습은 다음 틱에 보낸다
        return c.command(p, "shkequip show " + BOT, "착용 장비", T);
    }

    private static boolean line(List<String> show, String start, String part) {
        return show.stream().anyMatch(line -> line.startsWith(start) && line.contains(part));
    }

    private static void openLook(Ctx c, Bot p) {
        c.command(p, "장비 외형", null, 200);
    }

    private static void press(Ctx c, Bot p, int cell) {
        click(c, p, cell, ClickType.LEFT);
        c.ticks(3);
    }

    private static boolean titled(Ctx c, Bot p, String text) {
        return c.await(() -> titleNow(p).contains(text), T);
    }

    private static void close(Ctx c, Bot p) {
        c.run(() -> p.player().closeInventory());
        c.ticks(2);
    }

    private static void locked(Ctx c, Bot p) {
        c.scenario("LOOK-locked", REFS, () -> {
            c.clearInventory(p);
            hold(c, p, SHIRT, 1, "장비 착용", "착용했습니다");
            var worn = show(c, p);
            c.check("LOOK-worn-shown", "갑옷 칸이 아닌 부위의 장비도 겉옷 칸에 그려 보인다", line(worn, "- 보이는 모습 겉옷", "look/shirt.-.-.-.-.-"),
                    worn.toString());

            c.run(() -> p.player().getInventory().setItem(0, Ctx.item(MASK, 1)));
            openLook(c, p);
            press(c, p, HAND);
            boolean told = titled(c, p, "해금해 주세요");
            c.check("LOOK-locked", "해금하기 전에는 외형 칸에 넣지 못하고 아이템이 그대로", told && c.count(p, MASK) == 1, "제목=" + told);

            press(c, p, 14); // 상의 숨기기
            var hidden = show(c, p);
            c.check("LOOK-hide-free", "숨기기는 해금하지 않아도 쓴다", !line(hidden, "- 보이는 모습 겉옷", "look/"), hidden.toString());
            openLook(c, p);
            press(c, p, 14);
            var again = show(c, p);
            c.check("LOOK-unhide", "다시 누르면 보인다", line(again, "- 보이는 모습 겉옷", "look/shirt"), again.toString());
            close(c, p);
        });
    }

    private static void unlock(Ctx c, Bot p) {
        c.scenario("LOOK-unlock", REFS, () -> {
            c.console("shkcredit give " + BOT + " 2400 look");
            c.ticks(20);
            openLook(c, p);
            press(c, p, UNLOCK);
            boolean asked = titled(c, p, "한 번 더 누르면 2,500 CD");
            press(c, p, UNLOCK);
            boolean poor = titled(c, p, "크레딧이 부족");
            c.check("LOOK-poor", "한 번 더 확인하고, 크레딧이 모자라면 해금되지 않고 잔액이 그대로", asked && poor && credits(c, p, "2,400"),
                    "확인=" + asked + " 부족=" + poor);

            c.console("shkcredit give " + BOT + " 5000 look");
            c.ticks(20);
            press(c, p, UNLOCK);
            titled(c, p, "한 번 더 누르면");
            click(c, p, UNLOCK, ClickType.LEFT);
            click(c, p, UNLOCK, ClickType.LEFT);
            click(c, p, UNLOCK, ClickType.LEFT);
            boolean done = titled(c, p, "해금했습니다");
            c.sleep(1_000);
            c.check("LOOK-unlock", "연달아 눌러도 2,500 CD가 한 번만 빠지고 해금된다", done && credits(c, p, "4,900"), "제목=" + done);
            close(c, p);
        });
    }

    private static boolean credits(Ctx c, Bot p, String expected) {
        return Ctx.has(c.command(p, "크레딧", "보유 크레딧", T), expected);
    }

    private static void put(Ctx c, Bot p) {
        c.scenario("LOOK-put", REFS, () -> {
            c.clearInventory(p);
            c.run(() -> p.player().getInventory().setItem(0, Ctx.item(MASK, 1)));
            openLook(c, p);
            press(c, p, HAND);
            c.sleep(1_500);
            var shown = show(c, p);
            c.check("LOOK-put", "외형에 넣으면 소지품에서 사라지고 보이기만 한다. 최대 체력은 늘지 않는다", c.count(p, MASK) == 0
                    && line(shown, "- 외형", MASK) && line(shown, "- 보이는 모습 머리", "mask") && max(c, p).equals("100"),
                    shown + " 최대체력=" + max(c, p));

            c.run(() -> p.player().getInventory().setItem(0, Ctx.item(MASK, 1)));
            openLook(c, p);
            press(c, p, HAND);
            boolean blocked = titled(c, p, "벗어 주세요");
            c.run(() -> p.player().getInventory().setItem(0, Ctx.item(RING, 1)));
            press(c, p, HAND);
            boolean notLook = titled(c, p, "외형에 넣을 수 없는");
            c.check("LOOK-refuse", "이미 찬 부위와 외형 칸이 없는 반지는 넣지 못하고 아이템이 그대로", blocked && notLook && c.count(p, RING) == 1,
                    "겹침=" + blocked + " 반지=" + notLook);

            c.clearInventory(p);
            c.run(() -> {
                for (int slot = 0; slot < 36; slot++) {
                    p.player().getInventory().setItem(slot, new ItemStack(org.bukkit.Material.STONE, 64));
                }
            });
            openLook(c, p);
            press(c, p, 16);
            boolean full = titled(c, p, "빈 칸이 필요");
            var kept = show(c, p);
            c.clearInventory(p);
            openLook(c, p);
            press(c, p, 16);
            click(c, p, 16, ClickType.LEFT);
            click(c, p, 16, ClickType.LEFT);
            c.ticks(3);
            c.check("LOOK-take", "소지품이 가득 차면 꺼내지 못하고, 자리가 있으면 한 개만 나온다", full && line(kept, "- 외형", MASK)
                    && c.count(p, MASK) == 1 && !line(show(c, p), "- 외형", MASK), "가득=" + full + " 개수=" + c.count(p, MASK));

            c.clearInventory(p);
            c.run(() -> p.player().getInventory().setItem(0, Ctx.item(MASK, 1)));
            openLook(c, p);
            press(c, p, HAND);
            close(c, p);
            die(c, p);
            var after = show(c, p);
            c.check("LOOK-death", "사망하면 착용한 상의만 닳고 외형은 그대로 남는다", line(after, "- 상의", "9/10") && line(after, "- 외형", MASK)
                    && c.count(p, MASK) == 0, after.toString());
        });
    }

    private static void duty(Ctx c, Bot p) {
        c.scenario("LOOK-duty", REFS, () -> {
            var chief = c.join(CHIEF);
            c.console("shkcivil 임명 " + CHIEF + " medical chief");
            c.ticks(20);
            c.commandAny(chief, "공무 채용 " + BOT + " resident", 5_000, "채용", "이미");
            c.clearInventory(p);
            openLook(c, p);
            press(c, p, 14); // 상의 숨기기
            close(c, p);
            var before = show(c, p);
            var in = c.commandAny(p, "공무 출근", 5_000, "출근", "이미");
            var on = show(c, p);
            c.check("LOOK-duty-on", "출근하면 외형과 숨기기가 꺼져 실제로 착용한 것만 보인다", Ctx.has(in, "출근")
                    && line(before, "- 보이는 모습 머리", "mask") && !line(before, "- 보이는 모습 겉옷", "look/")
                    && !line(on, "- 보이는 모습 머리", "") && line(on, "- 보이는 모습 겉옷", "look/shirt") && line(on, "- 외형", MASK),
                    before + " → " + in + " " + on);

            c.commandAny(p, "공무 퇴근", 5_000, "퇴근");
            var off = show(c, p);
            c.check("LOOK-duty-off", "퇴근하면 출근 전 외형과 숨기기로 돌아온다", line(off, "- 보이는 모습 머리", "mask")
                    && !line(off, "- 보이는 모습 겉옷", "look/"), off.toString());
        });
    }

    private static void rejoin(Ctx c, Bot p) {
        c.scenario("LOOK-duty-quit", REFS, () -> {
            c.commandAny(p, "공무 출근", 5_000, "출근", "이미");
            c.run(p::quit);
            c.sleep(1_000);
            var back = join(c);
            c.sleep(1_500);
            var on = show(c, back);
            c.check("LOOK-duty-resume", "출근한 채 다시 들어오면 외형과 숨기기가 꺼진 근무 중 모습 그대로다", !line(on, "- 보이는 모습 머리", "")
                    && line(on, "- 보이는 모습 겉옷", "look/shirt") && line(on, "- 외형", MASK), on.toString());
            restored(c, back, "LOOK-duty-quit", "출근한 채 나갔다가 들어와도 외형·숨기기·해금이 그대로");
            c.commandAny(back, "공무 출근", 5_000, "출근", "이미");
        });
    }

    private static void afterRestart(Ctx c) {
        c.scenario("LOOK-restart", REFS, () -> {
            var p = join(c);
            c.sleep(1_500);
            restored(c, p, "LOOK-restart", "출근한 채 재시작해도 외형·숨기기·해금이 그대로");
        });
    }

    private static void restored(Ctx c, Bot p, String id, String expect) {
        c.commandAny(p, "공무 퇴근", 1_500, "퇴근");
        var shown = show(c, p);
        openLook(c, p);
        c.clearInventory(p);
        press(c, p, 16);
        int taken = c.count(p, MASK);
        c.run(() -> p.player().getInventory().setItem(0, p.player().getInventory().getItem(firstMask(p))));
        c.run(() -> {
            for (int slot = 1; slot < 36; slot++) {
                p.player().getInventory().setItem(slot, null);
            }
        });
        press(c, p, HAND);
        close(c, p);
        c.check(id, expect, line(shown, "- 보이는 모습 머리", "mask") && !line(shown, "- 보이는 모습 겉옷", "look/")
                && line(shown, "- 상의", SHIRT) && taken == 1 && line(show(c, p), "- 외형", MASK) && c.count(p, MASK) == 0,
                shown + " 꺼낸 개수=" + taken);
    }

    private static int firstMask(Bot p) {
        var inventory = p.player().getInventory();
        for (int slot = 0; slot < 36; slot++) {
            if (inventory.getItem(slot) != null) {
                return slot;
            }
        }
        throw new IllegalStateException("꺼낸 장비가 소지품에 없습니다");
    }
}
