package kr.shkworld.shktown.command.civil;

import kr.shkworld.shktown.core.civil.CivilRules;
import kr.shkworld.shktown.core.civil.CivilRules.Agency;
import kr.shkworld.shktown.core.civil.CivilRules.Duty;
import kr.shkworld.shktown.core.civil.CivilRules.Rank;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.civil.CivilStorage;
import kr.shkworld.shktown.persistence.civil.CivilStorage.Member;
import kr.shkworld.shktown.service.civil.CivilService;
import kr.shkworld.shktown.service.civil.CivilService.Session;
import kr.shkworld.shktown.task.PlayerTasks;
import net.kyori.adventure.text.Component;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * 공무직 명령 (civil-service.md). {@code /공무}: 소속자 본인·기관 관리, {@code /shkcivil}: 운영진(기관장 임명 등).
 * 인사는 기관장만, 강제 퇴근·추가근무 승인은 설정의 직급만 한다.
 */
public final class CivilCommands {
    public static final String ADMIN = "shktown.civil.admin";
    private static final UUID SYSTEM = new UUID(0, 0);
    private static final List<String> SUBCOMMANDS = List.of("정보", "출근", "퇴근", "목록", "채용", "직급", "해임", "강제퇴근",
            "추가근무", "정원", "위험단계", "계급정원");

    private final JavaPlugin plugin;
    private final CivilService service;
    private final kr.shkworld.shktown.service.civil.CivilAlert alert;
    /** 기관장이 직급 정원을 정할 수 있는 기관과, 정할 수 있는 가장 높은 직급의 급 번호 (의료청: 2급 교수부터). */
    private final Map<String, Integer> rankQuotaMinGrade;
    private final CivilStorage storage;
    private final PlayerTasks tasks;
    private final Messages messages;
    /** 다른 기능이 붙이는 하위 명령 (예: 시청 전입 "안내"). 기본 하위 명령과 이름이 겹치면 안 된다. */
    private final Map<String, Extension> extensions;
    /** 기관장 임명 확인·수첩 칸 갱신 (POLICIES-POL-106). 전문 라이센스를 켜지 못했으면 null. */
    private final kr.shkworld.shktown.service.license.ProfessionalLicenseService licenses;

    /** 공무직 밖의 기능이 {@code /공무}에 붙이는 하위 명령. 공무직 소속 확인 뒤에 부른다. */
    public interface Extension {
        void run(Player player, String[] args);

        /** 두 번째 인자 탭 완성. */
        List<String> complete(Player player, String prefix);
    }

    private final kr.shkworld.shktown.service.audit.AdminAudit audit;

    public CivilCommands(JavaPlugin plugin, CivilService service, kr.shkworld.shktown.service.civil.CivilAlert alert,
                         Map<String, Integer> rankQuotaMinGrade, CivilStorage storage, PlayerTasks tasks, Messages messages,
                         Map<String, Extension> extensions, kr.shkworld.shktown.service.audit.AdminAudit audit,
                         kr.shkworld.shktown.service.license.ProfessionalLicenseService licenses) {
        this.audit = audit;
        if (extensions.keySet().stream().anyMatch(SUBCOMMANDS::contains)) {
            throw new IllegalArgumentException("기본 /공무 하위 명령과 겹침: " + extensions.keySet());
        }
        this.extensions = Map.copyOf(extensions);
        this.plugin = plugin;
        this.service = service;
        this.alert = alert;
        this.rankQuotaMinGrade = Map.copyOf(rankQuotaMinGrade);
        this.storage = storage;
        this.tasks = tasks;
        this.messages = messages;
        this.licenses = licenses;
    }

    public void enable() {
        var civil = Objects.requireNonNull(plugin.getCommand("공무"), "plugin.yml에 없는 명령: 공무");
        var player = new PlayerCommand();
        civil.setExecutor(player);
        civil.setTabCompleter(player);
        var admin = Objects.requireNonNull(plugin.getCommand("shkcivil"), "plugin.yml에 없는 명령: shkcivil");
        var adminCommand = new AdminCommand();
        admin.setExecutor(adminCommand);
        admin.setTabCompleter(adminCommand);
    }

    private static Optional<Rank> rank(Agency agency, String text) {
        return agency.ranks().stream().filter(r -> r.code().equalsIgnoreCase(text) || r.name().equals(text)).findFirst();
    }

    private static String hm(long seconds) {
        return (seconds / 3600) + "시간 " + (seconds % 3600 / 60) + "분";
    }

    // ---- /공무 ----

    private final class PlayerCommand implements TabExecutor {
        @Override
        public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(messages.get("common.player-only"));
                return true;
            }
            var sub = args.length == 0 ? "정보" : args[0];
            var session = service.session(player.getUniqueId());
            if (session.isEmpty()) {
                player.sendMessage(messages.get("civil.not-member"));
                return true;
            }
            var me = session.get();
            switch (sub) {
                case "정보" -> info(player, me);
                case "출근" -> clockIn(player);
                case "퇴근" -> {
                    if (!service.clockOut(player)) {
                        player.sendMessage(messages.get(me.head() ? "civil.head-no-clock" : "civil.not-on-duty"));
                    }
                }
                case "목록" -> list(player, me.agency());
                case "채용" -> hire(player, me, args);
                case "직급" -> changeRank(player, me, args);
                case "해임" -> dismiss(player, me, args);
                case "강제퇴근" -> forceOut(player, me, args);
                case "추가근무" -> approve(player, me, args);
                case "정원" -> cap(player, me, args);
                case "위험단계" -> alertLevel(player, me, args);
                case "계급정원" -> rankQuota(player, me, args);
                default -> {
                    var extension = extensions.get(sub);
                    if (extension != null) {
                        extension.run(player, args);
                    } else {
                        player.sendMessage(messages.get("civil.usage"));
                    }
                }
            }
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
            if (args.length == 1) {
                return Stream.concat(SUBCOMMANDS.stream(), extensions.keySet().stream().sorted())
                        .filter(s -> s.startsWith(args[0])).toList();
            }
            if (args.length == 2 && extensions.containsKey(args[0]) && sender instanceof Player player) {
                return extensions.get(args[0]).complete(player, args[1]);
            }
            if (args.length == 2 && args[0].equals("계급정원") && sender instanceof Player player) {
                return service.session(player.getUniqueId()).map(s -> quotaRanks(s.agency()).stream().map(Rank::name)
                        .filter(n -> n.startsWith(args[1])).toList()).orElse(List.of());
            }
            if (args.length == 2 && args[0].equals("위험단계") && sender instanceof Player player) {
                return service.session(player.getUniqueId()).flatMap(s -> alert.settings(s.agency().id()))
                        .map(s -> s.levels().stream().map(kr.shkworld.shktown.service.civil.CivilAlert.Level::name)
                                .filter(n -> n.startsWith(args[1])).toList()).orElse(List.of());
            }
            if (args.length == 2 && Stream.of("채용", "직급", "해임", "강제퇴근", "추가근무").anyMatch(args[0]::equals)) {
                return null; // 접속 중인 플레이어 이름
            }
            if (args.length == 3 && Stream.of("채용", "직급").anyMatch(args[0]::equals) && sender instanceof Player player) {
                return service.session(player.getUniqueId()).map(s -> s.agency().ranks().stream()
                        .filter(r -> !r.head()).map(Rank::name).filter(n -> n.startsWith(args[2])).toList()).orElse(List.of());
            }
            return List.of();
        }
    }

    private void info(Player player, Session me) {
        var duty = me.duty();
        player.sendMessage(messages.get("civil.info", "agency", me.agency().name(), "rank", me.rank().name(),
                "state", me.head() && duty.isPresent() ? "기관장(출퇴근 없음)" : duty.isEmpty() ? "근무 없음"
                        : me.onDuty() ? "출근" : "퇴근"));
        if (duty.isEmpty()) {
            return;
        }
        var d = duty.get();
        player.sendMessage(messages.get("civil.info-today", "worked", hm(me.workedSeconds()), "paid", me.paidHours(),
                "max", d.basicHours() + (me.overtimeAllowed() ? d.overtimeHours() : 0),
                "unit", CivilRules.hourLabel(service.hourSeconds()),
                "overtime", me.overtimeAllowed() ? "허용" : "승인 필요", "afk", me.afk() ? " (AFK: 시간 정지)" : ""));
    }

    private void clockIn(Player player) {
        var result = service.clockIn(player);
        var session = service.session(player.getUniqueId()).orElseThrow();
        switch (result) {
            case OK -> player.sendMessage(messages.get("civil.clocked-in", "agency", session.agency().name(),
                    "worked", hm(session.workedSeconds())));
            case HEAD -> player.sendMessage(messages.get("civil.head-no-clock"));
            case ALREADY -> player.sendMessage(messages.get("civil.already-on-duty"));
            case NO_DUTY -> player.sendMessage(messages.get("civil.no-duty"));
            case FULL -> player.sendMessage(messages.get("civil.full", "cap", service.cap(session.agency().id())));
            case CLOSED -> player.sendMessage(messages.get("civil.closed"));
            case NOT_MEMBER -> player.sendMessage(messages.get("civil.not-member"));
        }
    }

    private void list(Player player, Agency agency) {
        tasks.run(player, c -> storage.members(c, agency.id()), members -> {
            player.sendMessage(messages.get("civil.list-header", "agency", agency.name(), "count", members.size(),
                    "duty", service.staffOnDuty(agency.id()), "cap", service.cap(agency.id())));
            for (var member : members) {
                var rank = agency.rank(member.rank()).map(Rank::name).orElse(member.rank());
                var online = plugin.getServer().getPlayer(member.id());
                var state = online == null ? "미접속" : service.session(member.id()).map(s -> s.working()
                        ? (s.afk() ? "근무 중(AFK)" : "근무 중") : "접속").orElse("접속");
                player.sendMessage(messages.get("civil.list-line", "rank", rank, "player", member.name(), "state", state));
            }
        }, () -> player.sendMessage(messages.get("civil.unavailable")));
    }

    private boolean requireHead(Player player, Session me) {
        if (!me.head()) {
            player.sendMessage(messages.get("civil.head-only"));
            return false;
        }
        return true;
    }

    private boolean requireRole(Player player, Session me, java.util.function.Function<Duty, java.util.Set<String>> roles) {
        var duty = me.duty();
        if (duty.isEmpty() || !(me.head() || roles.apply(duty.get()).contains(me.rank().code()))) {
            player.sendMessage(messages.get("civil.no-authority"));
            return false;
        }
        return true;
    }

    /** /공무 채용 <플레이어> <직급>: 기관장이 접속 중인 무소속 플레이어를 채용한다. */
    private void hire(Player player, Session me, String[] args) {
        if (!requireHead(player, me)) {
            return;
        }
        if (args.length < 3) {
            player.sendMessage(messages.get("civil.usage"));
            return;
        }
        var target = plugin.getServer().getPlayerExact(args[1]);
        if (target == null) {
            player.sendMessage(messages.get("civil.target-offline", "player", args[1]));
            return;
        }
        var agency = me.agency();
        var rank = rank(agency, args[2]).filter(r -> !r.head());
        if (rank.isEmpty()) {
            player.sendMessage(messages.get("civil.bad-rank", "rank", args[2]));
            return;
        }
        var member = new Member(target.getUniqueId(), target.getName(), agency.id(), rank.get().code());
        var by = "head:" + player.getUniqueId();
        tasks.run(player, connection -> JdbcTransaction.run(connection, c -> {
            var existing = storage.member(c, target.getUniqueId());
            if (existing.isPresent()) {
                return "civil.already-member";
            }
            if (full(c, agency, rank.get(), target.getUniqueId())) {
                return "civil.quota-full";
            }
            storage.put(c, member, by, System.currentTimeMillis());
            return null;
        }), refusal -> done(player, target.getUniqueId(), refusal, "civil.hired", target.getName(), rank.get(), agency),
                () -> player.sendMessage(messages.get("civil.unavailable")));
    }

    /** /공무 직급 <플레이어> <직급>: 기관장이 자기 기관 직원의 직급을 바꾼다(승급·강등). */
    private void changeRank(Player player, Session me, String[] args) {
        if (!requireHead(player, me)) {
            return;
        }
        if (args.length < 3) {
            player.sendMessage(messages.get("civil.usage"));
            return;
        }
        var agency = me.agency();
        var rank = rank(agency, args[2]).filter(r -> !r.head());
        if (rank.isEmpty()) {
            player.sendMessage(messages.get("civil.bad-rank", "rank", args[2]));
            return;
        }
        var by = "head:" + player.getUniqueId();
        tasks.run(player, connection -> JdbcTransaction.run(connection, c -> {
            var member = storage.memberByName(c, agency.id(), args[1]);
            if (member.isEmpty() || member.get().id().equals(player.getUniqueId())) {
                return new Change(null, "civil.not-our-member");
            }
            if (full(c, agency, rank.get(), member.get().id())) {
                return new Change(member.get(), "civil.quota-full");
            }
            storage.put(c, new Member(member.get().id(), member.get().name(), agency.id(), rank.get().code()), by,
                    System.currentTimeMillis());
            return new Change(member.get(), null);
        }), change -> done(player, change.member() == null ? null : change.member().id(), change.refusal(),
                "civil.rank-changed", change.member() == null ? args[1] : change.member().name(), rank.get(), agency),
                () -> player.sendMessage(messages.get("civil.unavailable")));
    }

    private record Change(Member member, String refusal) {}

    /** /공무 해임 <플레이어>: 기관장이 자기 기관 직원을 해임한다. 출근 중이면 퇴근 처리된다. */
    private void dismiss(Player player, Session me, String[] args) {
        if (!requireHead(player, me)) {
            return;
        }
        if (args.length < 2) {
            player.sendMessage(messages.get("civil.usage"));
            return;
        }
        var agency = me.agency();
        tasks.run(player, connection -> JdbcTransaction.run(connection, c -> {
            var member = storage.memberByName(c, agency.id(), args[1]);
            if (member.isEmpty() || member.get().id().equals(player.getUniqueId())) {
                return new Change(null, "civil.not-our-member");
            }
            storage.remove(c, member.get().id());
            return new Change(member.get(), null);
        }), change -> {
            if (change.refusal() != null) {
                player.sendMessage(messages.get(change.refusal(), "player", args[1]));
                return;
            }
            service.forceOut(change.member().id(), "dismiss:" + player.getUniqueId());
            reload(change.member().id());
            slotsChanged(change.member().id());
            player.sendMessage(messages.get("civil.dismissed", "player", change.member().name(), "agency", agency.name()));
            plugin.getLogger().info("[공무직] 해임: " + change.member() + " by " + player.getName());
        }, () -> player.sendMessage(messages.get("civil.unavailable")));
    }

    /** /공무 강제퇴근 <플레이어>: 관리 직급이 같은 기관 출근자를 퇴근시킨다 (접속 종료 유예 중 포함). */
    private void forceOut(Player player, Session me, String[] args) {
        if (!requireRole(player, me, Duty::managers)) {
            return;
        }
        if (args.length < 2) {
            player.sendMessage(messages.get("civil.usage"));
            return;
        }
        var agency = me.agency();
        tasks.run(player, c -> storage.memberByName(c, agency.id(), args[1]), member -> {
            if (member.isEmpty() || member.get().id().equals(player.getUniqueId())) {
                player.sendMessage(messages.get("civil.not-our-member", "player", args[1]));
                return;
            }
            boolean out = service.forceOut(member.get().id(), player.getName());
            player.sendMessage(messages.get(out ? "civil.forced" : "civil.target-not-on-duty", "player", member.get().name()));
        }, () -> player.sendMessage(messages.get("civil.unavailable")));
    }

    /** /공무 추가근무 <플레이어>: 승인 직급이 같은 기관 직원의 오늘 추가근무를 승인한다. */
    private void approve(Player player, Session me, String[] args) {
        if (!requireRole(player, me, Duty::approvers)) {
            return;
        }
        if (args.length < 2) {
            player.sendMessage(messages.get("civil.usage"));
            return;
        }
        var agency = me.agency();
        var day = service.rules().day(Instant.now());
        var by = "approver:" + player.getUniqueId();
        tasks.run(player, connection -> JdbcTransaction.run(connection, c -> {
            var member = storage.memberByName(c, agency.id(), args[1]);
            if (member.isEmpty()) {
                return Optional.<Member>empty();
            }
            storage.approveOvertime(c, member.get().id(), day, agency.id(), by, System.currentTimeMillis());
            return member;
        }), member -> {
            if (member.isEmpty()) {
                player.sendMessage(messages.get("civil.not-our-member", "player", args[1]));
                return;
            }
            service.overtimeApproved(member.get().id(), day);
            player.sendMessage(messages.get("civil.overtime-approved", "player", member.get().name()));
            var target = plugin.getServer().getPlayer(member.get().id());
            if (target != null) {
                target.sendMessage(messages.get("civil.overtime-granted", "player", player.getName()));
            }
            plugin.getLogger().info("[공무직] 추가근무 승인: " + member.get().name() + " " + day + " by " + player.getName());
        }, () -> player.sendMessage(messages.get("civil.unavailable")));
    }

    /** /공무 정원 [수]: 동시 출근 한도 조회, 기관장은 하한 이상으로 바꾼다. */
    private void cap(Player player, Session me, String[] args) {
        var agency = me.agency();
        var duty = me.duty();
        if (duty.isEmpty()) {
            player.sendMessage(messages.get("civil.no-duty"));
            return;
        }
        if (args.length < 2) {
            player.sendMessage(messages.get("civil.cap", "duty", service.staffOnDuty(agency.id()), "cap", service.cap(agency.id())));
            return;
        }
        if (!requireHead(player, me)) {
            return;
        }
        int cap;
        try {
            cap = Integer.parseInt(args[1]);
        } catch (NumberFormatException e) {
            cap = -1;
        }
        int min = duty.get().minCap();
        if (cap < min || cap > 1000) {
            player.sendMessage(messages.get("civil.bad-cap", "min", min));
            return;
        }
        int value = cap;
        tasks.run(player, connection -> JdbcTransaction.run(connection, c -> {
            storage.setCap(c, agency.id(), value, "head:" + player.getUniqueId(), System.currentTimeMillis());
            return value;
        }), saved -> {
            service.capChanged(agency.id(), saved);
            player.sendMessage(messages.get("civil.cap-set", "cap", saved));
            plugin.getLogger().info("[공무직] 동시 출근 한도: " + agency.id() + " " + saved + " by " + player.getName());
        }, () -> player.sendMessage(messages.get("civil.unavailable")));
    }

    /** /공무 위험단계 [단계]: 근무자는 현재 단계를 보고, 기관장·changers 직급은 바꾼다 (2단계 ③). */
    private void alertLevel(Player player, Session me, String[] args) {
        var agency = me.agency().id();
        var settings = alert.settings(agency);
        if (settings.isEmpty()) {
            player.sendMessage(messages.get("civil.alert.none"));
            return;
        }
        if (!me.working()) {
            player.sendMessage(messages.get("civil.alert.not-working"));
            return;
        }
        if (args.length < 2) {
            player.sendMessage(messages.get("civil.alert.current", "level", alert.current(agency).orElseThrow().name(),
                    "levels", levelNames(settings.get())));
            return;
        }
        if (!alert.canChange(me)) {
            player.sendMessage(messages.get("civil.no-authority"));
            return;
        }
        var level = settings.get().level(args[1]);
        if (level.isEmpty()) {
            player.sendMessage(messages.get("civil.alert.bad-level", "levels", levelNames(settings.get())));
            return;
        }
        alert.change(agency, level.get(), "member:" + player.getUniqueId(), me.rank().name() + " " + player.getName(),
                () -> { }, () -> player.sendMessage(messages.get("civil.unavailable")));
    }

    private static String levelNames(kr.shkworld.shktown.service.civil.CivilAlert.Settings settings) {
        return String.join(", ", settings.levels().stream().map(kr.shkworld.shktown.service.civil.CivilAlert.Level::name)
                .toList());
    }

    /** /shkcivil 위험단계 <기관> [단계]: 운영진 (대통령 역할이 없어 운영진 권한으로 대신 [임시]). */
    private void adminAlertLevel(CommandSender sender, String[] args) {
        var settings = alert.settings(args[1]);
        if (settings.isEmpty()) {
            sender.sendMessage(messages.get("civil.alert.none"));
            return;
        }
        if (args.length < 3) {
            sender.sendMessage(messages.get("civil.alert.current", "level", alert.current(args[1]).orElseThrow().name(),
                    "levels", levelNames(settings.get())));
            return;
        }
        var level = settings.get().level(args[2]);
        if (level.isEmpty()) {
            sender.sendMessage(messages.get("civil.alert.bad-level", "levels", levelNames(settings.get())));
            return;
        }
        var request = audit.request(sender, "alert.level", args, 3);
        if (request == null) {
            return;
        }
        var agency = args[1];
        var before = alert.current(agency).map(kr.shkworld.shktown.service.civil.CivilAlert.Level::name).orElse(null);
        alert.change(agency, level.get(), "admin:" + sender.getName(), net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                        .serialize(messages.get("civil.alert.admin-name")),
                () -> {
                    audit.recordAsync(request.done(null, agency, "기관 위험 단계 변경", before, level.get().name()));
                    sender.sendMessage(messages.get("civil.alert.changed-admin", "level", level.get().name()));
                },
                () -> sender.sendMessage(messages.get("civil.unavailable")));
    }

    /**
     * civil-service.yml {@code rank-quotas}: 기관 → {@code min-grade}. 그 급 번호 이상(아래 직급)의 정원을 기관장이 정한다.
     *
     * @throws IllegalArgumentException 근무 기관이 아니거나 급 번호가 1~7이 아닐 때
     */
    public static Map<String, Integer> parseRankQuotas(org.bukkit.configuration.ConfigurationSection section,
                                                       kr.shkworld.shktown.core.civil.CivilRules rules) {
        var result = new java.util.LinkedHashMap<String, Integer>();
        if (section == null) {
            return result;
        }
        for (var agency : section.getKeys(false)) {
            if (rules.agency(agency).flatMap(Agency::duty).isEmpty()) {
                throw new IllegalArgumentException("rank-quotas." + agency + ": 근무하는 기관이 아닙니다");
            }
            int minGrade = section.getInt(agency + ".min-grade", -1);
            if (minGrade < 1 || minGrade > 7) {
                throw new IllegalArgumentException("rank-quotas." + agency + ".min-grade는 1~7이어야 합니다: " + minGrade);
            }
            result.put(agency, minGrade);
        }
        return result;
    }

    /** 기관장이 정원을 정할 수 있는 직급 (기관장·설정 정원이 있는 직급 제외). */
    private List<Rank> quotaRanks(Agency agency) {
        var minGrade = rankQuotaMinGrade.get(agency.id());
        if (minGrade == null) {
            return List.of();
        }
        return agency.ranks().stream().filter(r -> !r.head() && r.grade() >= minGrade).toList();
    }

    private record QuotaLine(Rank rank, int count, int quota) {}

    /**
     * /공무 계급정원 [직급 수] (2단계 ① [초안 기획서 기준] 의료대원 3장 가): 근무자는 직급별 인원·정원을 보고, 기관장은
     * 정원을 정한다. 0은 제한 없음(초기값). 지금 그 직급 인원보다 낮게 정할 수 없다. 동시 출근 한도(/공무 정원)와는 별개다.
     */
    private void rankQuota(Player player, Session me, String[] args) {
        var agency = me.agency();
        var ranks = quotaRanks(agency);
        if (ranks.isEmpty()) {
            player.sendMessage(messages.get("civil.rank-quota.none"));
            return;
        }
        if (args.length < 3) {
            tasks.run(player, c -> {
                var lines = new ArrayList<QuotaLine>();
                for (var rank : ranks) {
                    lines.add(new QuotaLine(rank, storage.count(c, agency.id(), rank.code()), quota(c, agency, rank)));
                }
                return lines;
            }, lines -> {
                player.sendMessage(messages.get("civil.rank-quota.header", "agency", agency.name()));
                for (var line : lines) {
                    player.sendMessage(messages.get("civil.rank-quota.line", "rank", line.rank().name(),
                            "count", line.count(), "quota", line.quota() <= 0
                                    ? plain(messages.get("civil.rank-quota.unlimited")) : String.valueOf(line.quota())));
                }
            }, () -> player.sendMessage(messages.get("civil.unavailable")));
            return;
        }
        if (!requireHead(player, me)) {
            return;
        }
        var rank = rank(agency, args[1]).filter(ranks::contains);
        if (rank.isEmpty()) {
            player.sendMessage(messages.get("civil.rank-quota.bad-rank", "ranks",
                    String.join(", ", ranks.stream().map(Rank::name).toList())));
            return;
        }
        int value;
        try {
            value = Integer.parseInt(args[2]);
        } catch (NumberFormatException e) {
            value = -1;
        }
        if (value < 0 || value > 1000) {
            player.sendMessage(messages.get("civil.rank-quota.bad-number"));
            return;
        }
        int quota = value;
        var target = rank.get();
        tasks.run(player, connection -> JdbcTransaction.run(connection, c -> {
            int count = storage.countForUpdate(c, agency.id(), target.code());
            if (quota > 0 && quota < count) {
                return count;
            }
            storage.setRankQuota(c, agency.id(), target.code(), quota, "head:" + player.getUniqueId(),
                    System.currentTimeMillis());
            return -1;
        }), below -> {
            if (below >= 0) {
                player.sendMessage(messages.get("civil.rank-quota.below-count", "rank", target.name(), "count", below));
                return;
            }
            player.sendMessage(quota == 0 ? messages.get("civil.rank-quota.set-unlimited", "rank", target.name())
                    : messages.get("civil.rank-quota.set", "rank", target.name(), "quota", quota));
            plugin.getLogger().info("[공무직] 계급 정원: " + agency.id() + " " + target.code() + " " + quota + " by "
                    + player.getName());
        }, () -> player.sendMessage(messages.get("civil.unavailable")));
    }

    private static String plain(Component component) {
        return net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(component);
    }

    /** 그 직급의 정원: 기관장이 정한 값, 없으면 설정값 (0 = 제한 없음). 기관장급은 언제나 1. */
    private int quota(java.sql.Connection c, Agency agency, Rank rank) throws java.sql.SQLException {
        if (rank.head() || !quotaRanks(agency).contains(rank)) {
            return rank.quota();
        }
        return storage.rankQuota(c, agency.id(), rank.code()).orElse(rank.quota());
    }

    /** 그 직급 정원이 찼는가 (0 = 제한 없음). 대상이 이미 그 직급이면 찬 것으로 보지 않는다. */
    private boolean full(java.sql.Connection c, Agency agency, Rank rank, UUID target) throws java.sql.SQLException {
        int quota = quota(c, agency, rank);
        if (quota <= 0) {
            return false;
        }
        var current = storage.member(c, target);
        if (current.isPresent() && current.get().agency().equals(agency.id()) && current.get().rank().equals(rank.code())) {
            return false;
        }
        return storage.countForUpdate(c, agency.id(), rank.code()) >= quota;
    }

    private void done(CommandSender sender, UUID target, String refusal, String successKey, String name, Rank rank,
                      Agency agency) {
        if (refusal != null) {
            sender.sendMessage(messages.get(refusal, "player", name, "rank", rank.name()));
            return;
        }
        reload(target);
        slotsChanged(target);
        sender.sendMessage(messages.get(successKey, "player", name, "rank", rank.name(), "agency", agency.name()));
        var online = plugin.getServer().getPlayer(target);
        if (online != null && !Objects.equals(online, sender)) {
            online.sendMessage(messages.get("civil.appointed", "agency", agency.name(), "rank", rank.name()));
            if (rank.head()) {
                online.sendMessage(messages.get("civil.head-slots-notice"));
            }
        }
        plugin.getLogger().info("[공무직] 인사: " + name + " → " + agency.id() + " " + rank.code() + " by " + sender.getName());
    }

    /** 소속이 바뀌면 기관장 여부도 바뀐다: 전문 라이센스 수첩 칸 캐시를 비운다 (POL-106). */
    private void slotsChanged(UUID target) {
        if (licenses != null && target != null) {
            licenses.headChanged(target);
        }
    }

    private void reload(UUID target) {
        var online = target == null ? null : plugin.getServer().getPlayer(target);
        if (online != null) {
            service.load(online);
        }
    }

    // ---- /shkcivil (운영진) ----

    private final class AdminCommand implements TabExecutor {
        @Override
        public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
            if (!sender.hasPermission(ADMIN)) {
                sender.sendMessage(messages.get("common.no-permission"));
                return true;
            }
            if (args.length >= 4 && args[0].equals("임명")) {
                var request = audit.request(sender, "civil.appoint", args, 4);
                if (request != null) {
                    appoint(sender, args[1], args[2], args[3], request);
                }
            } else if (args.length >= 2 && args[0].equals("해임")) {
                var request = audit.request(sender, "civil.remove", args, 2);
                if (request != null) {
                    remove(sender, args[1], request);
                }
            } else if (args.length >= 2 && args[0].equals("위험단계")) {
                adminAlertLevel(sender, args);
            } else if (args.length >= 2 && args[0].equals("목록")) {
                var agency = service.rules().agency(args[1]);
                if (agency.isEmpty()) {
                    sender.sendMessage(messages.get("civil.bad-agency", "agency", args[1]));
                } else {
                    adminList(sender, agency.get());
                }
            } else {
                sender.sendMessage(Component.text("/shkcivil 임명 <플레이어> <기관> <직급> <사유...> | 해임 <플레이어> <사유...>"
                        + " | 목록 <기관> | 위험단계 <기관> [단계 <사유...>]  기관: "
                        + String.join(", ", service.rules().agencies().keySet())));
            }
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
            if (args.length == 1) {
                return Stream.of("임명", "해임", "목록", "위험단계").filter(s -> s.startsWith(args[0])).toList();
            }
            if (args.length == 2 && args[0].equals("위험단계")) {
                return alert.all().keySet().stream().filter(a -> a.startsWith(args[1])).toList();
            }
            if (args.length >= 5 && args[0].equals("임명")) {
                return audit.completeReason("civil.appoint", args, 4);
            }
            if (args.length >= 3 && args[0].equals("해임")) {
                return audit.completeReason("civil.remove", args, 2);
            }
            if (args.length >= 4 && args[0].equals("위험단계")) {
                return audit.completeReason("alert.level", args, 3);
            }
            if (args.length == 3 && args[0].equals("위험단계")) {
                return alert.settings(args[1]).map(CivilCommands::levelNames).map(n -> List.of(n.split(", ")))
                        .orElse(List.of()).stream().filter(n -> n.startsWith(args[2])).toList();
            }
            if (args.length == 2 && !args[0].equals("목록")) {
                return null;
            }
            if ((args.length == 3 && args[0].equals("임명")) || (args.length == 2 && args[0].equals("목록"))) {
                var prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
                return service.rules().agencies().keySet().stream().filter(a -> a.startsWith(prefix)).toList();
            }
            if (args.length == 4 && args[0].equals("임명")) {
                return service.rules().agency(args[2]).map(a -> a.ranks().stream().map(Rank::code)
                        .filter(c -> c.startsWith(args[3])).toList()).orElse(List.of());
            }
            return List.of();
        }
    }

    private Optional<OfflinePlayer> known(String name) {
        var online = plugin.getServer().getPlayerExact(name);
        if (online != null) {
            return Optional.of(online);
        }
        return Optional.ofNullable(plugin.getServer().getOfflinePlayerIfCached(name));
    }

    /** 운영진 임명: 기관장 포함 모든 직급. 다른 기관 소속이면 옮긴다. */
    private void appoint(CommandSender sender, String name, String agencyId, String rankText, kr.shkworld.shktown.service.audit.AdminAudit.Request request) {
        var agency = service.rules().agency(agencyId);
        if (agency.isEmpty()) {
            sender.sendMessage(messages.get("civil.bad-agency", "agency", agencyId));
            return;
        }
        var rank = rank(agency.get(), rankText);
        if (rank.isEmpty()) {
            sender.sendMessage(messages.get("civil.bad-rank", "rank", rankText));
            return;
        }
        var target = known(name);
        if (target.isEmpty()) {
            sender.sendMessage(messages.get("civil.target-unknown", "player", name));
            return;
        }
        var id = target.get().getUniqueId();
        var display = target.get().getName() == null ? name : target.get().getName();
        var by = sender instanceof Player p ? "admin:" + p.getUniqueId() : "console";
        tasks.run(SYSTEM, connection -> JdbcTransaction.run(connection, c -> {
            // 기관장은 전문 슬롯을 전부 점유한다 (POL-106). 장착 중인 전문 라이센스가 있으면 자동 해제(자격증 소멸) 대신 임명을 거부한다.
            // 슬롯 행 잠금이 필요하므로 이 트랜잭션의 첫 문장이어야 한다.
            if (rank.get().head() && licenses != null && !licenses.equippedForAppointment(c, id).isEmpty()) {
                return "civil.head-license-equipped";
            }
            if (full(c, agency.get(), rank.get(), id)) {
                return "civil.quota-full";
            }
            var before = storage.member(c, id).map(m -> m.agency() + " " + m.rank()).orElse("없음");
            storage.put(c, new Member(id, display, agency.get().id(), rank.get().code()), by, System.currentTimeMillis());
            audit.record(c, request.done(id, display, "공무직 임명", before, agency.get().id() + " " + rank.get().code()));
            return null;
        }), refusal -> done(sender, id, refusal, "civil.hired", display, rank.get(), agency.get()),
                () -> sender.sendMessage(messages.get("civil.unavailable")));
    }

    private void remove(CommandSender sender, String name, kr.shkworld.shktown.service.audit.AdminAudit.Request request) {
        var target = known(name);
        if (target.isEmpty()) {
            sender.sendMessage(messages.get("civil.target-unknown", "player", name));
            return;
        }
        var id = target.get().getUniqueId();
        var display = target.get().getName() == null ? name : target.get().getName();
        tasks.run(SYSTEM, connection -> JdbcTransaction.run(connection, c -> {
            var before = storage.member(c, id);
            if (before.isEmpty() || !storage.remove(c, id)) {
                return false;
            }
            audit.record(c, request.done(id, display, "공무직 해임", before.get().agency() + " " + before.get().rank(), "없음"));
            return true;
        }), removed -> {
            if (!removed) {
                sender.sendMessage(messages.get("civil.not-member-target", "player", name));
                return;
            }
            service.forceOut(id, sender.getName());
            reload(id);
            slotsChanged(id);
            sender.sendMessage(messages.get("civil.dismissed", "player", name, "agency", "-"));
        }, () -> sender.sendMessage(messages.get("civil.unavailable")));
    }

    private void adminList(CommandSender sender, Agency agency) {
        tasks.run(SYSTEM, c -> storage.members(c, agency.id()), members -> {
            sender.sendMessage(messages.get("civil.list-header", "agency", agency.name(), "count", members.size(),
                    "duty", service.staffOnDuty(agency.id()), "cap", service.cap(agency.id())));
            for (var member : members) {
                sender.sendMessage(messages.get("civil.list-line", "rank",
                        agency.rank(member.rank()).map(Rank::name).orElse(member.rank()), "player", member.name(),
                        "state", plugin.getServer().getPlayer(member.id()) == null ? "미접속" : "접속"));
            }
        }, () -> sender.sendMessage(messages.get("civil.unavailable")));
    }
}
