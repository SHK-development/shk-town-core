package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.service.SafeShutdown;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Objects;

/**
 * {@code /shkstop <사유...>} 안전 종료 시작, {@code /shkstop cancel <사유...>} 취소, {@code /shkstop status} 상태.
 * <b>서버 콘솔 전용</b> (operations.md).
 */
public final class ServerCommands {
    private final JavaPlugin plugin;
    private final SafeShutdown shutdown;
    private final kr.shkworld.shktown.service.audit.AdminAudit audit;

    public ServerCommands(JavaPlugin plugin, SafeShutdown shutdown, kr.shkworld.shktown.service.audit.AdminAudit audit) {
        this.audit = audit;
        this.plugin = plugin;
        this.shutdown = shutdown;
    }

    public void enable() {
        Objects.requireNonNull(plugin.getCommand("shkstop"), "plugin.yml에 없는 명령: shkstop")
                .setExecutor((sender, command, label, args) -> {
                    if (!(sender instanceof ConsoleCommandSender)) {
                        sender.sendMessage("안전 종료 명령은 서버 콘솔에서만 실행할 수 있습니다.");
                        return true;
                    }
                    if (args.length == 0) {
                        return false;
                    }
                    if (args.length == 1 && args[0].equalsIgnoreCase("status")) {
                        sender.sendMessage(shutdown.status());
                        return true;
                    }
                    if (shutdown.maintenanceDraining()) {
                        // 점검 직전 차단은 /shkmaint가 시작했고 점검이 켜지면 스스로 풀린다 (QA 039 F1·F2)
                        sender.sendMessage(args[0].equalsIgnoreCase("cancel")
                                ? "지금은 점검 직전 차단 중입니다. 점검 예약 취소는 /shkmaint cancel <사유>로 해 주세요."
                                : "점검 직전 차단 중이라 종료 준비를 시작할 수 없습니다. /shkmaint cancel로 예약을 취소하거나 점검이 켜진 뒤 다시 실행해 주세요.");
                        return true;
                    }
                    if (args[0].equalsIgnoreCase("cancel")) {
                        var request = audit.request(sender, "stop.cancel", args, 1);
                        if (request == null) {
                            return true;
                        }
                        boolean cancelled = shutdown.cancel();
                        if (cancelled) {
                            audit.recordAsync(request.done(null, "server", "안전 종료 준비 취소", "DRAINING", "OPEN"));
                        }
                        sender.sendMessage(cancelled ? "안전 종료 준비를 취소했습니다."
                                : "취소할 종료 준비가 없습니다 (이미 종료 중이면 취소할 수 없음).");
                        return true;
                    }
                    var request = audit.request(sender, "stop.start", args, 0);
                    if (request == null) {
                        return true;
                    }
                    boolean started = shutdown.begin(request.reason());
                    if (started) {
                        audit.recordAsync(request.done(null, "server", "안전 종료 준비 시작", "OPEN", "DRAINING"));
                    }
                    sender.sendMessage(started
                            ? "안전 종료 준비를 시작했습니다 (최대 " + shutdown.timeout().toSeconds() + "초 대기). 상태: /shkstop status"
                            : "이미 종료를 준비 중이거나 종료 중입니다. 상태: /shkstop status");
                    return true;
                });
    }
}
