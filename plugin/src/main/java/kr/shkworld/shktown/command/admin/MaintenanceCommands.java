package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.core.common.MaintenanceFlow;
import kr.shkworld.shktown.service.audit.AdminAudit;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.Clock;
import java.time.Duration;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * {@code /shkmaint start <분> <사유...>} 점검 예약, {@code cancel <사유...>} 취소, {@code end <사유...>} 점검 종료,
 * {@code status} 상태 (operations.md 8.1). 상태 조회를 뺀 동작은 사유를 받아 관리 행위로 기록한다 (POL-101). 콘솔이나 {@code shktown.maintenance.admin} 권한자. 점검 켜기·추방·접속 차단·남은 시간 방송은
 * Maintenance 플러그인이 하고, 이 명령은 켜지기 직전 신규 요청 차단(드레인)을 함께 건다.
 */
public final class MaintenanceCommands {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.of("Asia/Seoul"));

    private final JavaPlugin plugin;
    private final MaintenanceFlow flow;
    private static final List<String> ACTIONS = List.of("start", "cancel", "end", "status");

    private final Clock clock;
    private final AdminAudit audit;

    public MaintenanceCommands(JavaPlugin plugin, MaintenanceFlow flow, Clock clock, AdminAudit audit) {
        this.plugin = plugin;
        this.flow = flow;
        this.clock = clock;
        this.audit = audit;
    }

    public void enable() {
        var command = Objects.requireNonNull(plugin.getCommand("shkmaint"), "plugin.yml에 없는 명령: shkmaint");
        command.setExecutor((sender, cmd, label, args) -> execute(sender, args));
        command.setTabCompleter((sender, cmd, label, args) -> complete(args));
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
    }

    private boolean execute(CommandSender sender, String[] args) {
        if (args.length == 0) {
            return false;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "start" -> start(sender, args);
            case "cancel" -> cancel(sender, args);
            case "end" -> end(sender, args);
            case "status" -> sender.sendMessage(status());
            default -> {
                return false;
            }
        }
        return true;
    }

    private void start(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage("사용법: /shkmaint start <분> <사유...>");
            return;
        }
        int minutes;
        try {
            minutes = Integer.parseInt(args[1]);
        } catch (NumberFormatException e) {
            minutes = -1;
        }
        var request = audit.request(sender, "maintenance.start", args, 2);
        if (request == null) {
            return;
        }
        var before = flow.phase().name();
        var result = flow.start(request.reason(), minutes, clock.instant());
        sender.sendMessage(switch (result) {
            case STARTED -> "점검을 " + minutes + "분 뒤로 예약했습니다 (사유: " + flow.reason().orElse("") + "). 상태: /shkmaint status";
            case MISSING_REASON -> "사유를 적어 주세요: /shkmaint start <분> <사유...>";
            case INVALID_MINUTES -> "분은 " + MaintenanceFlow.MIN_MINUTES + "~" + MaintenanceFlow.MAX_MINUTES + " 사이 정수여야 합니다.";
            case ALREADY_ACTIVE -> "이미 점검 중입니다. 끝내려면 /shkmaint end";
            case ALREADY_SCHEDULED -> "이미 점검 예약이 있습니다. 상태: /shkmaint status";
            case GATE_BUSY -> "안전 종료를 준비 중이라 점검을 예약할 수 없습니다. 상태: /shkstop status";
        });
        if (result == MaintenanceFlow.Start.STARTED) {
            audit.recordAsync(request.done(null, null, minutes + "분 뒤 점검", before, flow.phase().name()));
        }
    }

    private void cancel(CommandSender sender, String[] args) {
        var request = audit.request(sender, "maintenance.cancel", args, 1);
        if (request == null) {
            return;
        }
        var before = flow.phase().name();
        if (!flow.cancel()) {
            sender.sendMessage("취소할 점검 예약이 없습니다.");
            return;
        }
        audit.recordAsync(request.done(null, null, "점검 예약 취소", before, flow.phase().name()));
        sender.sendMessage("점검 예약을 취소했습니다. 신규 요청을 다시 받습니다.");
    }

    private void end(CommandSender sender, String[] args) {
        var request = audit.request(sender, "maintenance.end", args, 1);
        if (request == null) {
            return;
        }
        var before = flow.phase().name();
        if (!flow.end()) {
            sender.sendMessage("점검 모드가 켜져 있지 않습니다.");
            return;
        }
        audit.recordAsync(request.done(null, null, "점검 모드 끄기", before, "OFF"));
        sender.sendMessage("점검 모드를 껐습니다.");
    }

    private List<String> complete(String[] args) {
        if (args.length == 1) {
            return startingWith(ACTIONS, args[0]);
        }
        var action = args[0].toLowerCase(Locale.ROOT);
        return switch (action) {
            case "start" -> args.length == 2 ? startingWith(List.of("5", "10", "30"), args[1])
                    : audit.completeReason("maintenance.start", args, 2);
            case "cancel", "end" -> audit.completeReason("maintenance." + action, args, 1);
            default -> List.of();
        };
    }

    private static List<String> startingWith(List<String> options, String prefix) {
        return options.stream().filter(o -> o.startsWith(prefix)).toList();
    }

    private String status() {
        var builder = new StringBuilder("점검 단계=").append(flow.phase());
        flow.reason().ifPresent(r -> builder.append(", 사유=").append(r));
        flow.scheduledEnd().ifPresent(end -> builder.append(", 시작 예정=").append(TIME.format(end))
                .append(" (").append(Math.max(0, Duration.between(clock.instant(), end).toSeconds())).append("초 뒤)"));
        return builder.toString();
    }

    private void tick() {
        var log = plugin.getLogger();
        MaintenanceFlow.Event event;
        try {
            event = flow.tick(clock.instant());
        } catch (RuntimeException e) {
            // Maintenance 플러그인 호출 실패로 차단이 계속 남지 않게 푼다 (QA 039 F3)
            log.log(java.util.logging.Level.SEVERE, "점검 절차가 Maintenance 플러그인 오류로 멈췄습니다. 신규 요청 차단을 풀고 "
                    + "예약을 버립니다. /maintenance status로 점검 상태를 확인해 주세요.", e);
            flow.abandon();
            return;
        }
        switch (event) {
            case DRAIN_STARTED -> log.warning("점검 직전: 신규 접속·명령·채집·상점 거래를 막습니다.");
            case DRAIN_SKIPPED -> log.warning("점검 직전 차단을 건너뜁니다: 안전 종료가 이미 신규 요청을 막고 있습니다.");
            case ACTIVATED -> log.warning("점검 모드가 켜졌습니다. 신규 요청 차단을 풉니다 (점검 중 접속 허용 명단만 접속).");
            case ABORTED_EXTERNALLY -> log.warning("점검 예약이 Maintenance 명령으로 취소되었습니다. 신규 요청을 다시 받습니다.");
            case NOT_ACTIVATED -> log.severe("예약 시각이 지나도 점검 모드가 켜지지 않았습니다. 신규 요청 차단을 풉니다. /maintenance status 확인");
            case NONE -> { }
        }
    }
}
