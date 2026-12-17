package kr.shkworld.shktown.runtimetests;

import org.bukkit.Bukkit;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;

import java.util.UUID;

import static kr.shkworld.shktown.runtimetests.HealthPhases.ADMIN;
import static kr.shkworld.shktown.runtimetests.HealthPhases.hit;
import static kr.shkworld.shktown.runtimetests.HealthPhases.online;
import static kr.shkworld.shktown.runtimetests.HealthPhases.ph;
import static kr.shkworld.shktown.runtimetests.HealthPhases.set;
import static kr.shkworld.shktown.runtimetests.HealthPhases.settle;

/**
 * 119 선결제 돈 경로 (medical.md MEDICAL-REQ-001·002·006~009·011, 개발자 결정 2026-12-17 A안, RUNTIME_TESTS 3장).
 * PlaceholderAPI를 넣은 {@code medical}·{@code medical-crash}·{@code after-medical-crash} 단계.
 *
 * <ul>
 *   <li>MED-reject-refund: 대상이 내고(대리 신고), 구급대원 거절 → 대상에게 30,000 환불, 거래 취소.</li>
 *   <li>MED-death-refund: 대상 잔액 부족 → 신고자가 내고, 대상 사망(기절 중 접속 종료) → 신고자에게 환불.</li>
 *   <li>MED-no-medic-refund: 유일한 구급대원 퇴근 → 활동 대원 없음 종료 → 환불.</li>
 *   <li>MED-rescue-settle: 수락 → AED 10초 → 기절 해제, 대원 +5,000, 중앙 국고 +25,000, 거래 확정, AED 1개 소모.</li>
 *   <li>MED-crash-recover: 선결제 보관 중 강제 종료(halt) → 다음 기동 복구가 낸 사람에게 환불, 거래 취소.</li>
 * </ul>
 * 한계: 신고는 대리 신고(/119 이름)로 한다(기절 중 채팅 "119" 직접 신고는 같은 결제 경로, 채팅 입구는 L4). AED 우클릭은
 * {@link PlayerInteractEntityEvent}를 직접 부른다. 지급 시작 뒤 크래시(보류)와 환불 실패는 계약 테스트
 * (RescuePaymentServiceContract)로 본다.
 */
final class MedicalPhases {
    private static final String REFS = "medical.md MEDICAL-REQ-001·002·006~009·011 (개발자 결정 2026-12-17 A안)";
    private static final String CHIEF = "mchief";
    private static final String MEDIC = "mmedic";
    private static final String REPORTER = "mrep";
    private static final String CRASH_TARGET = "mtcrash";
    private static final String AED = "shktown:civil_aed";
    private static final long FEE = 30_000;
    private static final long SHARE = 5_000;
    private static final long TREASURY = 25_000;
    private static final long T = 10_000;

    private MedicalPhases() {
    }

    static String run(Ctx c) {
        return switch (c.phase) {
            case "medical" -> flows(c);
            case "medical-crash" -> crash(c);
            default -> afterCrash(c);
        };
    }

    /** 의료청장을 임명하고 구급대원을 채용해 출근시킨다 (이미 돼 있으면 그대로). */
    private static Bot medicOnDuty(Ctx c) {
        var chief = c.join(CHIEF);
        var medic = c.join(MEDIC);
        c.console("shkcivil 임명 " + CHIEF + " medical chief");
        c.ticks(20);
        c.commandAny(chief, "공무 채용 " + MEDIC + " resident", 5_000, "채용", "이미");
        var lines = c.commandAny(medic, "공무 출근", 5_000, "출근", "이미");
        c.check("MED-setup", REFS + " 구급대원 출근", Ctx.has(lines, "출근") || Ctx.has(lines, "이미"), "응답=" + lines);
        return medic;
    }

    private static Bot fainted(Ctx c, String name, long money) {
        var bot = c.join(name, ADMIN);
        settle(c);
        c.setBalance(bot, money);
        set(c, bot, "health", 5);
        hit(c, bot.id, 2, null);
        c.await(() -> ph(c, bot.id, "health_fainted").equals("true"), 5_000);
        return bot;
    }

    private static long count(Ctx c, String state, UUID payer) {
        return c.coreScalar("SELECT COUNT(*) FROM economy_transactions WHERE tx_type = 'MEDICAL_RESCUE' AND state = ?"
                + " AND player_uuid = ?", state, payer.toString());
    }

    private static boolean report(Ctx c, Bot reporter, Bot target) {
        var lines = c.commandAny(reporter, "119 " + target.name, T, "신고", "부족", "결제", "준비");
        return Ctx.has(lines, "신고");
    }

    private static String flows(Ctx c) {
        var medic = medicOnDuty(c);
        var reporter = c.join(REPORTER);

        c.scenario("MED-reject-refund", REFS, () -> {
            c.setBalance(reporter, 0);
            var target = fainted(c, "mt1", 50_000);
            boolean reported = report(c, reporter, target);
            boolean paid = c.await(() -> Math.abs(c.balance(target) - (50_000 - FEE)) < 0.01, T);
            var reject = c.commandAny(medic, "119 거절 " + target.name, 5_000, "거절");
            boolean refunded = c.await(() -> Math.abs(c.balance(target) - 50_000) < 0.01, T);
            c.check("MED-reject-refund", REFS + " 대상 선결제 → 거절 → 대상 환불·거래 취소",
                    reported && paid && refunded && count(c, "CANCELLED", target.id) == 1 && count(c, "INTENT", target.id) == 0,
                    "신고=" + reported + " 결제=" + paid + " 환불=" + refunded + " 잔액=" + c.balance(target)
                            + " 취소=" + count(c, "CANCELLED", target.id) + " 거절응답=" + reject);
        });

        c.scenario("MED-death-refund", REFS, () -> {
            c.setBalance(reporter, 50_000);
            long cancelledBefore = count(c, "CANCELLED", reporter.id); // 신고자는 앞 시나리오와 같은 봇
            var target = fainted(c, "mt2", 10_000);
            boolean reported = report(c, reporter, target);
            boolean reporterPaid = c.await(() -> Math.abs(c.balance(reporter) - (50_000 - FEE)) < 0.01, T);
            c.run(target::quit); // 기절 중 접속 종료 = 사망
            boolean refunded = c.await(() -> Math.abs(c.balance(reporter) - 50_000) < 0.01, T);
            settle(c); // 이중 환불은 처음 맞는 순간 뒤에 잔액이 더 늘어나는 것으로 드러난다 (QA F5)
            double after = c.balance(reporter);
            long cancelled = count(c, "CANCELLED", reporter.id) - cancelledBefore;
            c.check("MED-death-refund", REFS + " 대상 잔액 부족 → 신고자 결제 → 대상 사망 → 신고자 환불 한 번",
                    reported && reporterPaid && refunded && Math.abs(after - 50_000) < 0.01 && cancelled == 1
                            && count(c, "INTENT", reporter.id) == 0,
                    "신고=" + reported + " 신고자결제=" + reporterPaid + " 환불=" + refunded + " 신고자잔액(뒤)=" + after
                            + " 새 취소=" + cancelled);
        });

        c.scenario("MED-no-medic-refund", REFS, () -> {
            c.setBalance(reporter, 0);
            var target = fainted(c, "mt3", 50_000);
            boolean reported = report(c, reporter, target);
            boolean paid = c.await(() -> Math.abs(c.balance(target) - (50_000 - FEE)) < 0.01, T);
            // 접속한 의료청장도 활동 대원으로 센다(근무 기관장, CivilService.active). 해임해 유일한 대원만 남긴다.
            c.console("shkcivil 해임 " + CHIEF);
            c.ticks(20);
            var out = c.commandAny(medic, "공무 퇴근", 5_000, "퇴근");
            boolean refunded = c.await(() -> Math.abs(c.balance(target) - 50_000) < 0.01, T);
            var back = c.commandAny(medic, "공무 출근", 5_000, "출근", "이미");
            c.check("MED-no-medic-refund", REFS + " 유일한 구급대원 퇴근 → 활동 대원 없음 → 환불",
                    reported && paid && refunded && count(c, "INTENT", target.id) == 0,
                    "신고=" + reported + " 결제=" + paid + " 환불=" + refunded + " 퇴근=" + out + " 재출근=" + back);
        });

        c.scenario("MED-rescue-settle", REFS, () -> {
            c.setBalance(reporter, 0);
            c.setBalance(medic, 0);
            var target = fainted(c, "mt4", 50_000);
            long treasuryBefore = treasury(c);
            boolean reported = report(c, reporter, target);
            boolean paid = c.await(() -> Math.abs(c.balance(target) - (50_000 - FEE)) < 0.01, T);
            var accept = c.commandAny(medic, "119 수락 " + target.name, 5_000, "수락", "담당");
            c.give(medic, AED, 1);
            c.run(() -> {
                var m = medic.player();
                m.teleport(online(target.id).getLocation().clone().add(1, 0, 0));
                for (int slot = 0; slot < 36; slot++) {
                    var stack = m.getInventory().getItem(slot);
                    if (stack != null && AED.equals(String.valueOf(net.momirealms.craftengine.bukkit.api.CraftEngineItems
                            .getCustomItemId(stack)))) {
                        m.getInventory().setItem(slot, m.getInventory().getItemInMainHand());
                        m.getInventory().setItemInMainHand(stack);
                        break;
                    }
                }
                Bukkit.getPluginManager().callEvent(new PlayerInteractEntityEvent(m, online(target.id), EquipmentSlot.HAND));
            });
            boolean revived = c.await(() -> ph(c, target.id, "health_fainted").equals("false"), 15_000);
            boolean shared = c.await(() -> Math.abs(c.balance(medic) - SHARE) < 0.01, T);
            boolean toTreasury = c.await(() -> treasury(c) - treasuryBefore == TREASURY, T);
            c.check("MED-rescue-settle", REFS + " AED 구조 성공 → 대원 5,000·중앙 국고 25,000·거래 확정·AED 소모",
                    reported && paid && revived && shared && toTreasury && count(c, "CONFIRMED", target.id) == 1
                            && c.count(medic, AED) == 0 && Math.abs(c.balance(target) - (50_000 - FEE)) < 0.01,
                    "신고=" + reported + " 결제=" + paid + " 수락=" + accept + " 기절해제=" + revived + " 대원잔액="
                            + c.balance(medic) + " 국고증가=" + (treasury(c) - treasuryBefore) + " 확정="
                            + count(c, "CONFIRMED", target.id) + " AED=" + c.count(medic, AED));
        });
        return "stop";
    }

    /** 중앙 국고에 들어간 119 몫 합계. */
    private static long treasury(Ctx c) {
        return c.coreScalar("SELECT COALESCE(SUM(delta), 0) FROM treasury_entries WHERE account_id = 'treasury'"
                + " AND actor = 'system:MEDICAL_RESCUE'");
    }

    private static String crash(Ctx c) {
        medicOnDuty(c);
        var reporter = c.join(REPORTER);
        c.scenario("MED-crash-prepare", REFS, () -> {
            c.setBalance(reporter, 0);
            var target = fainted(c, CRASH_TARGET, 50_000);
            boolean reported = report(c, reporter, target);
            boolean paid = c.await(() -> Math.abs(c.balance(target) - (50_000 - FEE)) < 0.01, T);
            c.check("MED-crash-prepare", REFS + " 선결제 보관 중 강제 종료 준비", reported && paid
                    && count(c, "INTENT", target.id) == 1, "신고=" + reported + " 결제=" + paid + " 잔액=" + c.balance(target));
        });
        return "halt";
    }

    private static String afterCrash(Ctx c) {
        c.scenario("MED-crash-recover", REFS, () -> {
            var target = c.join(CRASH_TARGET, ADMIN);
            boolean refunded = c.await(() -> Math.abs(c.balance(target) - 50_000) < 0.01, 20_000);
            long open = count(c, "INTENT", target.id);
            long cancelled = count(c, "CANCELLED", target.id);
            boolean logged = c.serverLog().contains("[119] 기동 복구");
            c.check("MED-crash-recover", REFS + " 강제 종료 뒤 기동 복구 → 낸 사람에게 환불, 거래 취소, 보류 없음",
                    refunded && open == 0 && cancelled == 1 && logged,
                    "잔액=" + c.balance(target) + " 미종료=" + open + " 취소=" + cancelled + " 복구로그=" + logged);
        });
        return "stop";
    }
}
