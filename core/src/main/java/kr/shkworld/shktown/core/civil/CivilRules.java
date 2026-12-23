package kr.shkworld.shktown.core.civil;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 공무직 기관·직급·근무 규칙 (docs/specs/public/civil-service.md, POLICIES-POL-090). {@code civil-service.yml}.
 *
 * @param afkAfter 활동이 없으면 AFK로 보는 시간 (CIVIL-OPEN-002, [임시] 5분)
 * @param zone     근무일 경계(00:00) 시간대
 */
public record CivilRules(Map<String, Agency> agencies, Duration afkAfter, ZoneId zone) {
    public CivilRules {
        if (afkAfter.isNegative() || afkAfter.isZero()) {
            throw new IllegalArgumentException("AFK 판정 시간은 0보다 커야 합니다: " + afkAfter);
        }
        agencies = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(agencies));
    }

    public Optional<Agency> agency(String id) {
        return Optional.ofNullable(agencies.get(id));
    }

    /**
     * 서버를 켠 채로 {@code next}로 바꿀 수 없는 이유 (없으면 빈 목록). 이미 소속된 사람이 있을 수 있는 기관·직급을 없애거나, 근무 여부와
     * 공금 계정을 바꾸는 일은 진행 중인 근무·급여와 어긋난다. 기관·직급 추가와 시급·시간·정원·물품 같은 값은 바꿀 수 있다.
     */
    public List<String> cannotSwitchTo(CivilRules next) {
        var reasons = new java.util.ArrayList<String>();
        for (var agency : agencies.values()) {
            var other = next.agencies.get(agency.id());
            if (other == null) {
                reasons.add("기관 삭제 " + agency.id());
                continue;
            }
            for (var rank : agency.ranks()) {
                var same = other.rank(rank.code());
                if (same.isEmpty()) {
                    reasons.add("직급 삭제 " + agency.id() + "." + rank.code());
                } else if (same.get().head() != rank.head()) {
                    reasons.add("기관장 직급 변경 " + agency.id() + "." + rank.code());
                }
            }
            if (!agency.duty().map(Duty::fundAccount).equals(other.duty().map(Duty::fundAccount))) {
                reasons.add("근무 여부·공금 계정 변경 " + agency.id());
            }
        }
        return List.copyOf(reasons);
    }

    /** 그 기관의 그 직급이 기관장급인가 (POLICIES-POL-106 판정). 모르는 기관·직급은 false. */
    public boolean isHead(String agencyId, String rankCode) {
        return agency(agencyId).flatMap(agency -> agency.rank(rankCode)).map(Rank::head).orElse(false);
    }

    /** 모든 기관의 기관 전용 물품 ID (퇴근할 때 없애는 물품). */
    public java.util.Set<String> issuedItems() {
        var ids = new java.util.LinkedHashSet<String>();
        for (var agency : agencies.values()) {
            agency.duty().ifPresent(duty -> ids.addAll(duty.offDutyItems()));
        }
        return java.util.Collections.unmodifiableSet(ids);
    }

    /** 본인 인벤토리에서만 옮길 수 있는 기관 전용 물품 ID: {@code own-inventory-only} 기관의 {@code off-duty-items}. */
    public java.util.Set<String> ownInventoryOnlyItems() {
        var ids = new java.util.LinkedHashSet<String>();
        for (var agency : agencies.values()) {
            agency.duty().filter(Duty::ownInventoryOnly).ifPresent(duty -> ids.addAll(duty.offDutyItems()));
        }
        return java.util.Collections.unmodifiableSet(ids);
    }

    /**
     * 접속·소속 변경 때 없앨 다른 기관 물품: {@code head-keeps-items} 기관의 물품은 기관장이 근무 밖에서도 가지고 있으므로,
     * 해임되거나 다른 기관으로 옮기면(접속 종료 중 변경 포함) 근무 여부와 관계없이 회수한다 (medical.md MEDICAL-REQ-015).
     * 지금 기관({@code currentAgency}, 소속이 없으면 null)의 물품은 근무 규칙대로 따로 다루므로 빼고, 지금 기관도 쓰는 ID도 뺀다.
     */
    public java.util.Set<String> formerAgencyItems(String currentAgency) {
        var current = currentAgency == null ? java.util.List.<String>of()
                : agency(currentAgency).flatMap(Agency::duty).map(Duty::offDutyItems).orElse(java.util.List.of());
        var ids = new java.util.LinkedHashSet<String>();
        for (var agency : agencies.values()) {
            if (!agency.id().equals(currentAgency)) {
                agency.duty().ifPresent(duty -> ids.addAll(duty.headKeptItems()));
            }
        }
        current.forEach(ids::remove);
        return java.util.Collections.unmodifiableSet(ids);
    }

    public LocalDate day(Instant now) {
        return LocalDate.ofInstant(now, zone);
    }

    /**
     * 직급. {@code grade} 0 = 기관장급, 1~7급.
     *
     * @param hourlyPay 기본근무 시급(세전). 근무하지 않는 기관은 0
     * @param quota     정원 (0 = 제한 없음). 기관장급은 언제나 1
     */
    public record Rank(String code, String name, int grade, long hourlyPay, int quota) {
        public Rank {
            if (code == null || !code.matches("[a-z0-9_]{1,24}")) {
                throw new IllegalArgumentException("직급 코드는 영문 소문자·숫자·밑줄 1~24자: " + code);
            }
            if (grade < 0 || grade > 7) {
                throw new IllegalArgumentException("직급 " + code + "의 급은 0(기관장급)~7: " + grade);
            }
            if (hourlyPay < 0 || quota < 0) {
                throw new IllegalArgumentException("직급 " + code + "의 시급·정원은 0 이상: " + hourlyPay + ", " + quota);
            }
            if (grade == 0) {
                quota = 1;
            }
        }

        public boolean head() {
            return grade == 0;
        }
    }

    /**
     * 기관. {@code duty}가 없으면 이름·직급·권한만 둔다(문화청·공소청·교육청, POL-090).
     */
    public record Agency(String id, String name, List<Rank> ranks, Optional<Duty> duty) {
        public Agency {
            if (id == null || !id.matches("[a-z0-9_]{1,24}")) {
                throw new IllegalArgumentException("기관 ID는 영문 소문자·숫자·밑줄 1~24자: " + id);
            }
            ranks = List.copyOf(ranks);
            if (ranks.stream().filter(Rank::head).count() != 1) {
                throw new IllegalArgumentException("기관 " + id + "에는 기관장급(0급) 직급이 정확히 하나 있어야 합니다");
            }
            if (ranks.stream().map(Rank::code).distinct().count() != ranks.size()) {
                throw new IllegalArgumentException("기관 " + id + "의 직급 코드가 겹칩니다");
            }
            if (duty.isPresent()) {
                for (var rank : ranks) {
                    if (rank.hourlyPay() <= 0) {
                        throw new IllegalArgumentException("근무하는 기관 " + id + "의 직급 " + rank.code() + " 시급이 없습니다");
                    }
                }
                for (var code : duty.get().allRoles()) {
                    if (ranks.stream().noneMatch(r -> r.code().equals(code))) {
                        throw new IllegalArgumentException("기관 " + id + " 근무 규칙에 없는 직급: " + code);
                    }
                }
            }
        }

        public Optional<Rank> rank(String code) {
            return ranks.stream().filter(r -> r.code().equals(code)).findFirst();
        }

        public Rank head() {
            return ranks.stream().filter(Rank::head).findFirst().orElseThrow();
        }
    }

    /**
     * 근무·급여 규칙.
     *
     * @param afkClocksOut     AFK면 즉시 퇴근 (시청). 아니면 출근을 유지하고 시간만 세지 않는다 (경찰·의료청)
     * @param disconnectGrace  접속 종료 뒤 근무를 유지하는 시간 (경찰·의료청 5분, 시청 0 = 즉시 퇴근)
     * @param overtimeApproval 일반 직원의 추가근무에 승인이 필요하다 (기관장은 언제나 자동)
     * @param approvalFreeGrade 이 급 이상(숫자가 같거나 작은) 직급은 추가근무 승인이 필요 없다. 0이면 기관장만
     *                          (경찰 경정 이상·청장, 경찰 기획서 주석 "경정 이상 승인 불필요? → yes", T-CORE-045)
     * @param managers         강제 퇴근 권한 직급 (기관장 포함)
     * @param approvers        추가근무 승인 직급 (기관장 포함)
     * @param afkNotify        직원 AFK를 알릴 직급
     * @param offDutyItems     퇴근할 때 없앨 기관 전용 물품 ID
     * @param ownInventoryOnly 기관 전용 물품을 본인 기본 인벤토리·장비 칸(과 기관 창고)에서만 옮길 수 있다 (의료청 [의료], 의료대원 타.③)
     * @param headKeepsItems   기관장은 퇴근해도 기관 전용 물품을 지니고 있다 (의료대원 타.④ "청장 제외")
     * @param headKeptItems    {@code offDutyItems} 중 기관장만 퇴근해도 지니는 물품 (경찰 장비, CIVIL-REQ-027: 청장은 무기고 사이에서 장비를 운반한다)
     */
    public record Duty(int basicHours, int overtimeHours, long overtimePay, int taxPercent, boolean afkClocksOut,
                       Duration disconnectGrace, boolean overtimeApproval, int minCap, String fundAccount, String fundName,
                       Set<String> managers, Set<String> approvers, Set<String> afkNotify, List<String> offDutyItems,
                       boolean ownInventoryOnly, boolean headKeepsItems, Set<String> headKeptItems,
                       int approvalFreeGrade) {
        /** 기관장만 승인 없이 추가근무하는 기관. */
        public Duty(int basicHours, int overtimeHours, long overtimePay, int taxPercent, boolean afkClocksOut,
                    Duration disconnectGrace, boolean overtimeApproval, int minCap, String fundAccount, String fundName,
                    Set<String> managers, Set<String> approvers, Set<String> afkNotify, List<String> offDutyItems,
                    boolean ownInventoryOnly, boolean headKeepsItems, Set<String> headKeptItems) {
            this(basicHours, overtimeHours, overtimePay, taxPercent, afkClocksOut, disconnectGrace, overtimeApproval, minCap,
                    fundAccount, fundName, managers, approvers, afkNotify, offDutyItems, ownInventoryOnly, headKeepsItems,
                    headKeptItems, 0);
        }

        /** 기관장 예외 물품이 없는 기관. */
        public Duty(int basicHours, int overtimeHours, long overtimePay, int taxPercent, boolean afkClocksOut,
                    Duration disconnectGrace, boolean overtimeApproval, int minCap, String fundAccount, String fundName,
                    Set<String> managers, Set<String> approvers, Set<String> afkNotify, List<String> offDutyItems,
                    boolean ownInventoryOnly, boolean headKeepsItems) {
            this(basicHours, overtimeHours, overtimePay, taxPercent, afkClocksOut, disconnectGrace, overtimeApproval, minCap,
                    fundAccount, fundName, managers, approvers, afkNotify, offDutyItems, ownInventoryOnly, headKeepsItems,
                    Set.of());
        }

        public Duty {
            if (basicHours < 0 || overtimeHours < 0 || basicHours + overtimeHours > 24) {
                throw new IllegalArgumentException("기본·추가 근무시간이 올바르지 않습니다: " + basicHours + ", " + overtimeHours);
            }
            if (overtimePay < 0 || taxPercent < 0 || taxPercent > 100 || minCap < 1 || disconnectGrace.isNegative()) {
                throw new IllegalArgumentException("추가근무 시급·세율(0~100)·동시 출근 하한(1 이상)·유예시간이 올바르지 않습니다");
            }
            if (approvalFreeGrade < 0 || approvalFreeGrade > 7) {
                throw new IllegalArgumentException("추가근무 승인 면제 급은 0~7: " + approvalFreeGrade);
            }
            if (fundAccount == null || !fundAccount.matches("[a-z0-9_-]{1,32}")) {
                throw new IllegalArgumentException("공금 계정 ID가 올바르지 않습니다: " + fundAccount);
            }
            managers = Set.copyOf(managers);
            approvers = Set.copyOf(approvers);
            afkNotify = Set.copyOf(afkNotify);
            offDutyItems = List.copyOf(offDutyItems);
            headKeptItems = Set.copyOf(headKeptItems);
        }

        /** 퇴근(또는 근무 끝) 때 없앨 물품. 기관장은 {@code headKeepsItems}면 모두, 아니면 {@code headKeptItems}만 없애지 않는다. */
        public List<String> itemsToRemove(boolean head) {
            if (!head) {
                return offDutyItems;
            }
            if (headKeepsItems) {
                return List.of();
            }
            return headKeptItems.isEmpty() ? offDutyItems : offDutyItems.stream().filter(id -> !headKeptItems.contains(id)).toList();
        }

        /** 기관장이 근무 밖에서도 지니는 물품: 해임·기관 이동 때 회수한다. */
        public Set<String> headKeptItems() {
            return headKeepsItems ? Set.copyOf(offDutyItems) : headKeptItems;
        }

        /** 이 직급의 추가근무에 승인이 필요한가. */
        public boolean needsApproval(Rank rank) {
            return overtimeApproval && !rank.head() && rank.grade() > approvalFreeGrade;
        }

        Set<String> allRoles() {
            var all = new java.util.HashSet<String>(managers);
            all.addAll(approvers);
            all.addAll(afkNotify);
            return all;
        }

        /** 유급 근무 1시간의 정식 길이(초). 알파 가속(time.yml scale.civil-duty)은 이 길이만 줄여 {@code hourSeconds}로 넘긴다. */
        public static final long HOUR_SECONDS = 3600;

        /** 그날 지급할 수 있는 시간 수 (정식 1시간 = 3600초). */
        public int payableHours(long workedSeconds, boolean overtimeAllowed) {
            return payableHours(workedSeconds, overtimeAllowed, HOUR_SECONDS);
        }

        /**
         * 그날 지급할 수 있는 시간 수: 누적 시간(내림) 중 기본 + (추가근무가 허용되면) 추가.
         *
         * @param hourSeconds 유급 1시간으로 치는 근무 초 (1 이상). 시간당 지급액·세금은 길이와 무관하다
         */
        public int payableHours(long workedSeconds, boolean overtimeAllowed, long hourSeconds) {
            long hours = workedSeconds / checked(hourSeconds);
            int cap = basicHours + (overtimeAllowed ? overtimeHours : 0);
            return (int) Math.min(hours, cap);
        }

        /** {@code hour}번째(1부터) 시간의 세전 급여: 기본근무는 직급 시급, 추가근무는 추가근무 시급만 (CIVIL-REQ-010). */
        public long gross(int hour, Rank rank) {
            if (hour < 1 || hour > basicHours + overtimeHours) {
                throw new IllegalArgumentException("유급 시간 밖: " + hour);
            }
            return hour <= basicHours ? rank.hourlyPay() : overtimePay;
        }

        /**
         * 추가근무 승인 대기 초: 추가근무가 허용되지 않은 채 기본 시간을 넘겨 쌓인 근무(추가근무 한도까지). 승인되면 이 시간이
         * 바로 지급되고, 승인 없이 자정이 지나면 소멸한다. 허용됐으면 0.
         */
        public long pendingOvertimeSeconds(long workedSeconds, boolean overtimeAllowed) {
            return pendingOvertimeSeconds(workedSeconds, overtimeAllowed, HOUR_SECONDS);
        }

        /** 위와 같고 유급 1시간의 길이만 {@code hourSeconds}초다. */
        public long pendingOvertimeSeconds(long workedSeconds, boolean overtimeAllowed, long hourSeconds) {
            if (overtimeAllowed) {
                return 0;
            }
            return Math.min(Math.max(0, workedSeconds - basicSeconds(hourSeconds)), overtimeSeconds(hourSeconds));
        }

        /** 기본근무를 채우는 데 걸리는 근무 초. 이 초를 넘은 근무가 추가근무다. */
        public long basicSeconds(long hourSeconds) {
            return basicHours * checked(hourSeconds);
        }

        /** 추가근무 한도를 채우는 데 걸리는 근무 초. */
        public long overtimeSeconds(long hourSeconds) {
            return overtimeHours * checked(hourSeconds);
        }

        private static long checked(long hourSeconds) {
            if (hourSeconds < 1) {
                throw new IllegalArgumentException("유급 1시간의 길이는 1초 이상이어야 합니다: " + hourSeconds);
            }
            return hourSeconds;
        }

        /** 그날 지급한 실수령 합계: 1~{@code paidHours}시간째 급여에서 세금을 뺀 값. */
        public long paidNet(int paidHours, Rank rank) {
            long total = 0;
            for (int hour = 1; hour <= Math.min(paidHours, basicHours + overtimeHours); hour++) {
                total += pay(gross(hour, rank)).net();
            }
            return total;
        }

        /** 세금(원 단위 내림)과 실수령액. */
        public Pay pay(long gross) {
            long tax = gross * taxPercent / 100;
            return new Pay(gross, tax, gross - tax);
        }
    }

    public record Pay(long gross, long tax, long net) {}

    /** 유급 1시간 길이의 표시: 3600 -> "1시간", 600 -> "10분", 90 -> "90초". */
    public static String hourLabel(long hourSeconds) {
        if (hourSeconds % 3600 == 0) {
            return hourSeconds / 3600 + "시간";
        }
        return hourSeconds % 60 == 0 ? hourSeconds / 60 + "분" : hourSeconds + "초";
    }
}
