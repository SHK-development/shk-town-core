package kr.shkworld.shktown.command.medical;

import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.medical.EmergencyDispatch;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.Objects;

/**
 * {@code /119 <이름>} 대리 신고(폰 119 앱이 부르는 명령, 사.②), {@code /119 수락|거절 <이름>} 구급대원 응답(사.④⑤).
 * 직접 신고는 기절 중 채팅 "119"다.
 */
public final class EmergencyCommands implements TabExecutor {
    private static final String ACCEPT = "수락";
    private static final String REJECT = "거절";

    private final JavaPlugin plugin;
    private final EmergencyDispatch dispatch;
    private final Messages messages;

    public EmergencyCommands(JavaPlugin plugin, EmergencyDispatch dispatch, Messages messages) {
        this.plugin = plugin;
        this.dispatch = dispatch;
        this.messages = messages;
    }

    public void enable() {
        var command = Objects.requireNonNull(plugin.getCommand("119"), "plugin.yml에 없는 명령: 119");
        command.setExecutor(this);
        command.setTabCompleter(this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "common.player-only");
            return true;
        }
        if (args.length == 0 && dispatch.reportSelf(player)) {
            return true;
        }
        boolean response = args.length == 2 && (args[0].equals(ACCEPT) || args[0].equals(REJECT));
        if (!(args.length == 1 || response)) {
            messages.send(player, "medical.usage");
            return true;
        }
        var target = plugin.getServer().getPlayerExact(args[args.length - 1]);
        if (target == null) {
            messages.send(player, "medical.target-offline", "target", args[args.length - 1]);
            return true;
        }
        if (!response) {
            dispatch.report(target, player);
        } else if (args[0].equals(ACCEPT)) {
            dispatch.accept(player, target);
        } else {
            dispatch.reject(player, target);
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        var names = plugin.getServer().getOnlinePlayers().stream().map(Player::getName);
        if (args.length == 1) {
            return java.util.stream.Stream.concat(java.util.stream.Stream.of(ACCEPT, REJECT), names)
                    .filter(s -> s.startsWith(args[0])).toList();
        }
        if (args.length == 2 && (args[0].equals(ACCEPT) || args[0].equals(REJECT))) {
            return names.filter(s -> s.startsWith(args[1])).toList();
        }
        return List.of();
    }
}
