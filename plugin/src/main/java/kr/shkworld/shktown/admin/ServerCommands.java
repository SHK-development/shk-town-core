package kr.shkworld.shktown.admin;

import kr.shkworld.shktown.platform.lifecycle.SafeShutdown;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Arrays;
import java.util.Objects;

/**
 * {@code /shkstop <사유...>} 안전 종료 시작, {@code /shkstop cancel} 취소, {@code /shkstop status} 상태.
 * <b>서버 콘솔 전용</b> (operations.md).
 */
public final class ServerCommands {
    private final JavaPlugin plugin;
    private final SafeShutdown shutdown;

    public ServerCommands(JavaPlugin plugin, SafeShutdown shutdown) {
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
                    if (args.length == 1 && args[0].equalsIgnoreCase("cancel")) {
                        sender.sendMessage(shutdown.cancel() ? "안전 종료 준비를 취소했습니다."
                                : "취소할 종료 준비가 없습니다 (이미 종료 중이면 취소할 수 없음).");
                        return true;
                    }
                    var reason = String.join(" ", Arrays.asList(args)).trim();
                    sender.sendMessage(shutdown.begin(reason)
                            ? "안전 종료 준비를 시작했습니다 (최대 " + shutdown.timeout().toSeconds() + "초 대기). 상태: /shkstop status"
                            : "이미 종료를 준비 중이거나 종료 중입니다. 상태: /shkstop status");
                    return true;
                });
    }
}
