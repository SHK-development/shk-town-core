package kr.shkworld.shktown.service.civil;

import java.text.NumberFormat;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import kr.shkworld.shktown.core.civil.CivilRules.Duty;
import kr.shkworld.shktown.service.civil.CivilService.Session;
import org.bukkit.OfflinePlayer;

/**
 * 폰 공무직 앱 값 (PM 지시 2026-12-17 ①(e), 공무직 1단계 재사용, POL-090 추가근무 승인). 표시 전용이고 메인 스레드에서 읽는다.
 * 행동은 기존 명령이 한다: {@code /공무 출근|퇴근}, 승인은 {@code /공무 추가근무 <이름>}.
 *
 * <p>params ({@code civil_...}). 소속이 아니거나 접속 세션이 없으면 {@code civil_member}만 false이고 나머지는 빈 값:
 * <ul>
 *   <li>{@code civil_member}, {@code civil_agency}, {@code civil_rank}, {@code civil_head}(true/false)</li>
 *   <li>{@code civil_state}: {@code on_duty | off_duty | head}(기관장, 출퇴근 없음) {@code | no_duty}(근무 없는 기관)</li>
 *   <li>{@code civil_afk}(true/false, AFK면 근무 시간이 멈춘다)</li>
 *   <li>{@code civil_worked}("2시간 15분"), {@code civil_worked_minutes}: 오늘 누적 근무</li>
 *   <li>{@code civil_paid_hours}, {@code civil_payable_max}(오늘 받을 수 있는 시간, 추가근무 허용 여부 반영),
 *       {@code civil_basic_hours}, {@code civil_overtime_hours}(추가근무 한도)</li>
 *   <li>{@code civil_pay_today}("324,000", 실수령 합계), {@code civil_pay_today_raw}, {@code civil_hourly}(직급 시급, 세전)</li>
 *   <li>{@code civil_overtime_state}: {@code allowed}(승인됐거나 승인 필요 없음) {@code | pending}(기본 시간을 넘겨 승인 대기)
 *       {@code | not_yet}(아직 기본 시간 안)</li>
 *   <li>{@code civil_overtime_pending_minutes}: 승인 대기 중인 추가근무 분 (승인 없이 자정이 지나면 소멸)</li>
 *   <li>{@code civil_can_approve}: 추가근무 승인 직급(또는 기관장)인가</li>
 *   <li>{@code civil_approval_count}, {@code civil_approval_<n>_name|minutes}: 승인 직급만, 같은 기관에서 접속 중이고 승인 대기가
 *       있는 직원 (대기 분이 많은 순, n은 1부터)</li>
 * </ul>
 */
public final class CivilPlaceholders {
    private static final String PREFIX = "civil_";
    private static final String APPROVAL = "approval_";

    private final CivilService service;

    public CivilPlaceholders(CivilService service) {
        this.service = service;
    }

    /** @return 모르는 키면 null */
    public String placeholder(OfflinePlayer player, String params) {
        var key = params.substring(PREFIX.length());
        var session = service.session(player.getUniqueId()).orElse(null);
        if (key.equals("member")) {
            return String.valueOf(session != null);
        }
        if (!known(key)) {
            return null;
        }
        if (session == null) {
            return "";
        }
        var duty = session.duty().orElse(null);
        return switch (key) {
            case "agency" -> session.agency().name();
            case "rank" -> session.rank().name();
            case "head" -> String.valueOf(session.head());
            case "state" -> duty == null ? "no_duty" : session.head() ? "head" : session.onDuty() ? "on_duty" : "off_duty";
            case "afk" -> String.valueOf(session.afk());
            case "worked" -> hoursMinutes(session.workedSeconds());
            case "worked_minutes" -> String.valueOf(session.workedSeconds() / 60);
            case "can_approve" -> String.valueOf(canApprove(session, duty));
            default -> duty == null ? "" : dutyValue(key, session, duty);
        };
    }

    private String dutyValue(String key, Session session, Duty duty) {
        return switch (key) {
            case "paid_hours" -> String.valueOf(session.paidHours());
            case "payable_max" -> String.valueOf(duty.basicHours() + (session.overtimeAllowed() ? duty.overtimeHours() : 0));
            case "basic_hours" -> String.valueOf(duty.basicHours());
            case "overtime_hours" -> String.valueOf(duty.overtimeHours());
            case "pay_today" -> number(duty.paidNet(session.paidHours(), session.rank()));
            case "pay_today_raw" -> String.valueOf(duty.paidNet(session.paidHours(), session.rank()));
            case "hourly" -> number(session.rank().hourlyPay());
            case "overtime_state" -> session.overtimeAllowed() ? "allowed"
                    : pendingSeconds(session, duty) > 0 ? "pending" : "not_yet";
            case "overtime_pending_minutes" -> String.valueOf(pendingSeconds(session, duty) / 60);
            case "approval_count" -> canApprove(session, duty) ? String.valueOf(waiting(session, duty).size()) : "";
            default -> approval(key, session, duty);
        };
    }

    /** {@code approval_<n>_name|minutes}. */
    private String approval(String key, Session session, Duty duty) {
        var rest = key.substring(APPROVAL.length());
        int split = rest.indexOf('_');
        int index;
        try {
            index = Integer.parseInt(rest.substring(0, split)) - 1;
        } catch (NumberFormatException e) {
            return "";
        }
        if (!canApprove(session, duty) || index < 0) {
            return "";
        }
        var list = waiting(session, duty);
        if (index >= list.size()) {
            return "";
        }
        var target = list.get(index);
        return rest.substring(split + 1).equals("name") ? target.name()
                : String.valueOf(pendingSeconds(target, duty) / 60);
    }

    private List<Session> waiting(Session me, Duty duty) {
        return service.online(me.agency().id()).stream()
                .filter(other -> pendingSeconds(other, duty) > 0)
                .sorted(Comparator.comparingLong((Session other) -> pendingSeconds(other, duty)).reversed()
                        .thenComparing(Session::name))
                .toList();
    }

    private static long pendingSeconds(Session session, Duty duty) {
        return session.head() ? 0 : duty.pendingOvertimeSeconds(session.workedSeconds(), session.overtimeAllowed());
    }

    /** /공무 추가근무 명령과 같은 판정: 기관장이거나 승인 직급. */
    private static boolean canApprove(Session session, Duty duty) {
        return duty != null && (session.head() || duty.approvers().contains(session.rank().code()));
    }

    /** 이 클래스가 답하는 키인가 (모르는 키는 PlaceholderAPI에 null로 돌려준다). */
    private static boolean known(String key) {
        if (key.startsWith(APPROVAL) && !key.equals("approval_count")) {
            return key.matches("approval_\\d+_(name|minutes)");
        }
        return List.of("agency", "rank", "head", "state", "afk", "worked", "worked_minutes", "can_approve", "paid_hours",
                "payable_max", "basic_hours", "overtime_hours", "pay_today", "pay_today_raw", "hourly", "overtime_state",
                "overtime_pending_minutes", "approval_count").contains(key);
    }

    /** /공무 정보와 같은 표기. */
    private static String hoursMinutes(long seconds) {
        return (seconds / 3600) + "시간 " + (seconds % 3600 / 60) + "분";
    }

    private static String number(long value) {
        return NumberFormat.getIntegerInstance(Locale.US).format(value);
    }
}
