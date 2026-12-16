package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.core.vitals.BuffTimers;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.vitals.VitalsService;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * {@code /shkvitals} 운영진 명령 (POLICIES-POL-089): 능력치 조회·설정, 버프 표시 시험(효과는 요리 개편 OPEN-025 전이라 표시만).
 * 접속한 플레이어만 대상이다.
 */
public final class VitalsCommands implements CommandExecutor {
    private final JavaPlugin plugin;
    private final VitalsService vitals;
    private final Messages messages;

    public VitalsCommands(JavaPlugin plugin, VitalsService vitals, Messages messages) {
        this.plugin = plugin;
        this.vitals = vitals;
        this.messages = messages;
    }

    public void enable() {
        Objects.requireNonNull(plugin.getCommand("shkvitals"), "plugin.yml에 없는 명령: shkvitals").setExecutor(this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(messages.get("vitals.admin-usage"));
            return true;
        }
        Player target = plugin.getServer().getPlayerExact(args[1]);
        if (target == null) {
            sender.sendMessage(messages.get("vitals.admin-offline", "player", args[1]));
            return true;
        }
        var id = target.getUniqueId();
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "get" -> sender.sendMessage(messages.get("vitals.admin-values", "player", target.getName(), "list",
                    vitals.vitalIds().stream()
                            .map(vital -> vital + " " + vitals.placeholder(id, vital) + " (" + vitals.placeholder(id, vital + "_state") + ")")
                            .collect(Collectors.joining(", "))));
            case "set" -> set(sender, target, args);
            case "buff" -> buff(sender, target, args);
            case "buffs" -> sender.sendMessage(messages.get("vitals.admin-buffs", "player", target.getName(), "list",
                    vitals.buffs(id).stream()
                            .map(buff -> buff.id() + " " + BuffTimers.clock(buff.secondsLeft(System.currentTimeMillis()))
                                    + (buff.uses() == null ? "" : " " + buff.uses() + "회"))
                            .collect(Collectors.joining(", "))));
            default -> sender.sendMessage(messages.get("vitals.admin-usage"));
        }
        return true;
    }

    private void set(CommandSender sender, Player target, String[] args) {
        if (args.length < 4) {
            sender.sendMessage(messages.get("vitals.admin-usage"));
            return;
        }
        double value;
        try {
            value = Double.parseDouble(args[3]);
        } catch (NumberFormatException error) {
            sender.sendMessage(messages.get("vitals.admin-usage"));
            return;
        }
        if (!Double.isFinite(value)) {
            sender.sendMessage(messages.get("vitals.admin-usage"));
            return;
        }
        if (!vitals.set(target, args[2], value)) {
            sender.sendMessage(messages.get("vitals.admin-not-loaded", "player", target.getName()));
            return;
        }
        sender.sendMessage(messages.get("vitals.admin-set", "player", target.getName(), "vital", args[2],
                "current", vitals.placeholder(target.getUniqueId(), args[2] + "_current")));
    }

    private void buff(CommandSender sender, Player target, String[] args) {
        if (args.length < 4) {
            sender.sendMessage(messages.get("vitals.admin-usage"));
            return;
        }
        long seconds;
        Integer uses = null;
        try {
            seconds = Long.parseLong(args[3]);
            if (args.length >= 5) {
                uses = Integer.parseInt(args[4]);
            }
        } catch (NumberFormatException error) {
            sender.sendMessage(messages.get("vitals.admin-usage"));
            return;
        }
        if (seconds < 1 || (uses != null && uses < 1)) {
            sender.sendMessage(messages.get("vitals.admin-usage"));
            return;
        }
        if (!vitals.addBuff(target.getUniqueId(), args[2], seconds * 1000, uses)) {
            sender.sendMessage(messages.get("vitals.admin-buff-unknown", "buff", args[2]));
            return;
        }
        sender.sendMessage(messages.get("vitals.admin-buff-added", "player", target.getName(), "buff", args[2],
                "seconds", seconds));
    }
}
