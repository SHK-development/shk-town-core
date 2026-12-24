package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.EquipmentPhases.hold;
import static kr.shkworld.shktown.runtimetests.EquipmentPhases.max;
import static kr.shkworld.shktown.runtimetests.Phases.T;

import java.util.List;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Container;
import org.bukkit.entity.ItemFrame;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/**
 * 경찰 방탄복·제복 (equipment.md EQUIP-REQ-070~074, civil-service.md CIVIL-REQ-004·023·027). 배포 기본 equipment.yml과
 * civil-service.yml의 품목을 그대로 쓰고, run.ps1은 본부 시설 한 곳과 짧은 접속 종료 유예만 더한다.
 */
final class PolicePhases {
    private static final String REFS = "equipment.md EQUIP-REQ-070~074, civil-service.md CIVIL-REQ-004·023·027";
    private static final String CHIEF = "polchief";
    private static final String OFFICER = "polofficer";
    private static final String VEST = "shktown:police_body_armor";
    private static final List<String> UNIFORM = List.of("shktown:police_uniform_head", "shktown:police_uniform_top",
            "shktown:police_uniform_legs", "shktown:police_uniform_feet", "shktown:police_uniform_outer");
    private static final String FUND = "SELECT balance FROM treasury_accounts WHERE account_id = 'police'";

    private static Location headquarters;
    private static Location away;
    private static Location armory;

    private PolicePhases() {}

    static String run(Ctx c) {
        var admin = c.join("poladmin", "shktown.mapsetup", "shktown.admin");
        var chief = c.join(CHIEF);
        var officer = EquipmentPhases.join(c, OFFICER);
        for (var bot : List.of(chief, officer)) {
            c.run(() -> bot.player().setGameMode(GameMode.SURVIVAL));
        }
        places(c, admin);
        c.console("shkcivil 임명 " + CHIEF + " police commissioner");
        c.console("shkcivil 임명 " + OFFICER + " police officer");
        c.ticks(40);
        clock(c, officer);
        wage(c, officer);
        buy(c, chief);
        wear(c, officer);
        storage(c, admin, officer);
        PoliceToolPhases.run(c, officer, away);
        leave(c, chief, officer);
        offline(c, officer);
        return "stop";
    }

    private static void places(Ctx c, Bot admin) {
        var world = c.main(() -> admin.player().getWorld());
        headquarters = TransitProbe.ground(c, world, 2000.5, 2000.5);
        away = TransitProbe.ground(c, world, 2060.5, 2000.5);
        armory = TransitProbe.ground(c, world, 2003.5, 2000.5);
        TransitProbe.register(c, admin, "police_hq", headquarters);
        c.run(() -> armory.getBlock().setType(Material.CHEST));
        TransitProbe.registerBlock(c, admin, "police_armory_hq", armory.clone().add(0, 1, 0));
    }

    private static void go(Ctx c, Bot p, Location at) {
        c.run(() -> p.player().teleport(at));
        c.ticks(5);
    }

    private static List<String> show(Ctx c, Bot p) {
        return c.command(p, "shkequip show " + OFFICER, "착용 장비", T);
    }

    private static int worn(List<String> show) {
        return (int) show.stream().filter(line -> line.contains("shktown:police_")).count();
    }

    private static int carried(Ctx c, Bot p) {
        int count = c.count(p, VEST);
        for (var item : UNIFORM) {
            count += c.count(p, item);
        }
        return count;
    }

    private static void clock(Ctx c, Bot p) {
        c.scenario("POL-clock", REFS, () -> {
            go(c, p, away);
            var far = c.commandAny(p, "공무 출근", 5_000, "경찰청에서", "출근했습니다");
            go(c, p, headquarters);
            var near = c.commandAny(p, "공무 출근", 5_000, "경찰청에서", "출근했습니다");
            go(c, p, away);
            var out = c.commandAny(p, "공무 퇴근", 5_000, "경찰청에서", "퇴근했습니다");
            c.check("POL-clock", "일반 경찰은 본부 밖에서 출근도 퇴근도 못 하고 본부에서는 된다", Ctx.has(far, "경찰청에서 출근")
                    && Ctx.has(near, "출근했습니다") && Ctx.has(out, "경찰청에서 퇴근"), far + " / " + near + " / " + out);
        });
    }

    /** 근무 시간을 DB에서 한 시간으로 맞춘 뒤 퇴근해 급여를 받고 거래 내역을 본다. */
    private static void wage(Ctx c, Bot p) {
        c.scenario("POL-wage-history", REFS, () -> {
            c.console("shktreasury deposit police 150000 runtime-police");
            go(c, p, headquarters);
            c.commandAny(p, "공무 출근", 5_000, "경찰청에서", "출근했습니다");
            c.command(p, "거래내역", "잔액", T);
            c.sleep(1_500);
            double before = c.balance(p);
            try (var core = c.core()) {
                Ctx.update(core, """
                        INSERT INTO civil_work_days (player_uuid, work_day, agency, worked_seconds, updated_at) VALUES (?, ?, 'police', 3600, 0)
                        ON DUPLICATE KEY UPDATE worked_seconds = 3600""", p.id.toString(),
                        java.sql.Date.valueOf(java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul"))));
            }
            c.commandAny(p, "공무 퇴근", 5_000, "경찰청에서", "퇴근했습니다");
            boolean paid = c.await(() -> c.balance(p) > before, T);
            long pay = Math.round(c.balance(p) - before);
            c.sleep(1_500);
            var history = c.command(p, "거래내역", "잔액", T);
            c.sleep(500);
            history.addAll(c.main(p::take));
            c.commandAny(p, "공무 출근", 5_000, "경찰청에서", "출근했습니다"); // 다음 시험은 근무 중인 상태에서 시작한다
            go(c, p, away);
            c.check("POL-wage-history", "거래 내역에 공무직 급여가 그 이름과 금액으로 한 번 남는다", paid && history.stream().filter(line ->
                    line.contains("공무직 급여") && line.contains(String.format("%,d", pay))).count() == 1, "지급 " + pay + " " + history);
        });
    }

    private static void buy(Ctx c, Bot chief) {
        c.scenario("POL-buy", REFS, () -> {
            c.console("shktreasury deposit police 50000 runtime-police");
            c.await(() -> c.coreScalar(FUND) >= 50_000, T);
            long before = c.coreScalar(FUND);
            c.clearInventory(chief);
            c.run(() -> {
                for (int slot = 0; slot < 32; slot++) {
                    chief.player().getInventory().setItem(slot, new ItemStack(Material.STONE, 64));
                }
            });
            var full = c.commandAny(chief, "경찰장비 구매 uniform", 5_000, "칸", "자리", "구매");
            c.sleep(1_000);
            c.check("POL-buy-full", "빈 칸이 4개면 제복 세트를 사지 못하고 공금도 그대로", carried(c, chief) == 0 && c.coreScalar(FUND) == before,
                    full + " 공금=" + c.coreScalar(FUND));
            c.clearInventory(chief);
            var bought = c.commandAny(chief, "경찰장비 구매 uniform", 5_000, "5개", "없");
            boolean each = UNIFORM.stream().allMatch(item -> c.count(chief, item) == 1);
            c.check("POL-buy", "제복 세트는 20,000원에 다섯 부위가 하나씩 들어온다", each && before - c.coreScalar(FUND) == 20_000,
                    bought + " 받은 개수=" + carried(c, chief) + " 공금 " + before + " → " + c.coreScalar(FUND));
        });
    }

    private static void wearAll(Ctx c, Bot p) {
        c.clearInventory(p);
        hold(c, p, VEST, 1, "장비 착용", "착용했습니다");
        for (var item : UNIFORM) {
            hold(c, p, item, 1, "장비 착용", "착용했습니다");
        }
    }

    private static void wear(Ctx c, Bot p) {
        c.scenario("POL-wear", REFS, () -> {
            wearAll(c, p);
            var shown = show(c, p);
            boolean strong = c.await(() -> max(c, p).equals("130"), T);
            c.check("POL-wear", "방탄복과 제복 다섯 부위를 함께 입고 최대 체력 +30", worn(shown) == 6 && Ctx.has(shown, "방탄복")
                    && carried(c, p) == 0 && strong, shown + " 최대체력=" + max(c, p));

            EquipmentPhases.die(c, p);
            var after = show(c, p);
            c.check("POL-death", "사망하면 여섯 개 모두 내구도가 1 줄고 입은 채로 남는다",
                    after.stream().filter(line -> line.contains("shktown:police_") && line.contains("9/10")).count() == 6, after.toString());
        });
    }

    private static boolean opens(Ctx c, Bot p, Inventory inventory) {
        return c.main(() -> {
            p.player().closeInventory();
            p.player().openInventory(inventory);
            boolean open = p.player().getOpenInventory().getTopInventory().equals(inventory);
            p.player().closeInventory();
            return open;
        });
    }

    private static void storage(Ctx c, Bot admin, Bot officer) {
        c.scenario("POL-storage", REFS, () -> {
            go(c, officer, headquarters);
            var chest = c.main(() -> ((Container) armory.getBlock().getState(false)).getInventory());
            var citizen = c.join("polcitizen");
            boolean stranger = opens(c, citizen, chest);
            boolean onDuty = opens(c, officer, chest);
            c.check("POL-armory", "근무 중인 경찰은 무기고를 열고 일반 시민은 열지 못한다", onDuty && !stranger,
                    "경찰=" + onDuty + " 시민=" + stranger);

            boolean framed = c.main(() -> {
                var frame = headquarters.getWorld().createEntity(headquarters, ItemFrame.class);
                officer.player().getInventory().setItemInMainHand(Ctx.item(VEST, 1));
                var event = new PlayerInteractEntityEvent(officer.player(), frame, EquipmentSlot.HAND);
                org.bukkit.Bukkit.getPluginManager().callEvent(event);
                return !event.isCancelled();
            });
            c.check("POL-frame", "경찰 장비는 액자에 걸 수 없다", !framed && c.count(officer, VEST) == 1, "걸림=" + framed);
            emptyBag(c, officer);
        });
    }

    /** 입고 있는 갑옷 칸은 두고 소지품만 비운다. */
    static void emptyBag(Ctx c, Bot p) {
        c.run(() -> p.player().getInventory().setStorageContents(new ItemStack[36]));
    }

    private static void leave(Ctx c, Bot chief, Bot p) {
        c.scenario("POL-leave", REFS, () -> {
            // 파괴된 방탄복을 우편에 둔다: 내구도 1로 만들어 입고 소지품을 채운 채 사망
            c.command(p, "장비 해제 방탄복", "벗었습니다", T);
            emptyBag(c, p);
            hold(c, p, VEST, 1, "shkequip durability " + OFFICER + " 1 10 " + Ctx.ADMIN_REASON, "바꿨습니다");
            c.command(p, "장비 착용", "착용했습니다", T);
            c.run(() -> {
                for (int slot = 0; slot < 36; slot++) {
                    p.player().getInventory().setItem(slot, new ItemStack(Material.STONE, 64));
                }
            });
            EquipmentPhases.die(c, p);
            var before = show(c, p);
            emptyBag(c, p);
            c.run(() -> {
                p.player().getInventory().setItem(3, Ctx.item(VEST, 1));
                for (int i = 0; i < PoliceToolPhases.TOOLS.size(); i++) {
                    p.player().getInventory().setItem(10 + i, Ctx.item(PoliceToolPhases.TOOLS.get(i), 1));
                }
                p.player().setItemOnCursor(Ctx.item(UNIFORM.get(1), 1));
            });
            go(c, p, headquarters);
            var out = c.commandAny(p, "공무 퇴근", 5_000, "경찰청에서", "퇴근했습니다");
            var after = show(c, p);
            boolean cursor = c.main(() -> p.player().getItemOnCursor().isEmpty());
            boolean normal = c.await(() -> max(c, p).equals("100"), T);
            var tools = PoliceToolPhases.TOOLS.stream().filter(item -> c.count(p, item) > 0).toList();
            c.check("POL-leave-tools", "퇴근하면 가방의 경찰 도구도 모두 사라진다", tools.isEmpty(), "남은 도구=" + tools);
            c.check("POL-leave", "퇴근하면 가방, 커서, 장비창, 우편의 파괴된 장비까지 사라지고 최대 체력이 돌아온다", Ctx.has(before, "우편 1개")
                    && worn(before) == 5 && Ctx.has(out, "퇴근했습니다") && worn(after) == 0 && Ctx.has(after, "우편 0개")
                    && carried(c, p) == 0 && cursor && normal, before + " → " + after + " 최대체력=" + max(c, p));

            var chest = c.main(() -> ((Container) armory.getBlock().getState(false)).getInventory());
            c.check("POL-armory-off", "퇴근한 경찰은 무기고를 열지 못한다", !opens(c, p, chest), "");

            c.commandAny(p, "공무 출근", 5_000, "출근했습니다", "경찰청에서");
            hold(c, p, VEST, 1, "장비 착용", "착용했습니다");
            EquipmentPhases.choose(c, p, 2); // 입던 방탄복은 1번에 보관된다
            c.run(() -> p.player().closeInventory());
            boolean kept = Ctx.has(show(c, p), "프리셋 1번: " + VEST);
            go(c, p, away);
            c.command(chief, "공무 강제퇴근 " + OFFICER, null, 500);
            boolean gone = c.await(() -> worn(show(c, p)) == 0, T);
            c.check("POL-forced", "강제 퇴근은 본부 밖에서도 되고 프리셋에 보관한 장비까지 사라진다", kept && gone && carried(c, p) == 0, show(c, p).toString());
            c.check("POL-chief", "청장이 가진 제복은 그대로다", carried(c, chief) == 5, "개수=" + carried(c, chief));
        });
    }

    private static void offline(Ctx c, Bot p) {
        c.scenario("POL-offline", REFS, () -> {
            go(c, p, headquarters);
            var in = c.commandAny(p, "공무 출근", 5_000, "출근했습니다", "경찰청에서");
            c.clearInventory(p);
            hold(c, p, VEST, 1, "장비 착용", "착용했습니다");
            int worn = worn(show(c, p));
            c.run(p::quit);
            c.sleep(75_000); // 접속 종료 유예 1분(run.ps1)
            var back = EquipmentPhases.join(c, OFFICER);
            boolean gone = c.await(() -> worn(show(c, back)) == 0, T);
            c.check("POL-offline", "나가 있는 동안 자동 퇴근되면 다음 접속 때 입고 있던 방탄복이 사라진다", worn == 1 && gone
                    && carried(c, back) == 0 && c.await(() -> max(c, back).equals("100"), T), in + " " + show(c, back));
        });
    }
}
