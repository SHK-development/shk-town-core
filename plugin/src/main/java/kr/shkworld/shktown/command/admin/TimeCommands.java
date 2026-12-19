package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.config.time.TimeSettings;
import kr.shkworld.shktown.service.audit.AdminAudit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.Objects;

/** 시간 설정 운영 명령 (shktown.time.admin): {@code /shktime reload <사유...>}로 time.yml(시간 배율·리셋 주기)을 다시 읽는다. */
public final class TimeCommands implements CommandExecutor, TabCompleter {
    private final JavaPlugin plugin;
    private final AdminAudit audit;

    public TimeCommands(JavaPlugin plugin, AdminAudit audit) {
        this.plugin = plugin;
        this.audit = audit;
    }

    public void enable() {
        var command = Objects.requireNonNull(plugin.getCommand("shktime"), "plugin.yml에 없는 명령: shktime");
        command.setExecutor(this);
        command.setTabCompleter(this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0 || !args[0].equalsIgnoreCase("reload")) {
            sender.sendMessage("/shktime reload <사유...>");
            return true;
        }
        var request = audit.request(sender, "time.reload", args, 1);
        if (request == null) {
            return true;
        }
        boolean loaded = TimeSettings.reload(plugin);
        if (loaded) {
            audit.recordAsync(request.done(null, TimeSettings.FILE, "시간 설정 다시 읽기", null, null));
        }
        sender.sendMessage(loaded ? "time.yml을 다시 읽었습니다. 다음 작업부터 적용됩니다 (경고는 콘솔 로그)."
                : "time.yml을 읽지 못했습니다. 이전 설정을 그대로 씁니다 (콘솔 로그 확인).");
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length >= 2 && args[0].equalsIgnoreCase("reload")) {
            return audit.completeReason("time.reload", args, 1);
        }
        return args.length == 1 && "reload".startsWith(args[0].toLowerCase(java.util.Locale.ROOT))
                ? List.of("reload") : List.of();
    }
}
