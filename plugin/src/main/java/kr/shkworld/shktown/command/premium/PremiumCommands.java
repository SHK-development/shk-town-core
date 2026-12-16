package kr.shkworld.shktown.command.premium;

import kr.shkworld.shktown.listener.premium.PremiumEnder;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.premium.PremiumStorage;
import kr.shkworld.shktown.service.premium.PremiumStatus;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.Duration;
import java.util.Objects;

/**
 * {@code /엔더창고}(폰 프리미엄 앱 버튼이 부름, PREMIUM-REQ-003)와 운영 명령 {@code /shkpremium give <플레이어> <일>},
 * {@code /shkpremium info <플레이어>} (테스트·보상용). 지급은 남은 기간 뒤에 더한다.
 */
public final class PremiumCommands {
    static final String ADMIN_PERMISSION = "shktown.premium.admin";
    static final int MAX_DAYS = 3650;

    private final JavaPlugin plugin;
    private final PlayerTasks tasks;
    private final PremiumStorage storage;
    private final PremiumStatus status;
    private final PremiumEnder ender;
    private final Messages messages;

    public PremiumCommands(JavaPlugin plugin, PlayerTasks tasks, PremiumStorage storage, PremiumStatus status,
                           PremiumEnder ender, Messages messages) {
        this.plugin = plugin;
        this.tasks = tasks;
        this.storage = storage;
        this.status = status;
        this.ender = ender;
        this.messages = messages;
    }

    public void enable() {
        Objects.requireNonNull(plugin.getCommand("엔더창고"), "plugin.yml에 없는 명령: 엔더창고")
                .setExecutor((sender, command, label, args) -> {
                    if (sender instanceof Player player) {
                        ender.open(player);
                    } else {
                        sender.sendMessage(messages.get("common.player-only"));
                    }
                    return true;
                });
        Objects.requireNonNull(plugin.getCommand("shkpremium"), "plugin.yml에 없는 명령: shkpremium")
                .setExecutor((sender, command, label, args) -> {
                    admin(sender, args);
                    return true;
                });
    }

    private void admin(CommandSender sender, String[] args) {
        if (!sender.hasPermission(ADMIN_PERMISSION)) {
            sender.sendMessage(messages.get("common.no-permission"));
            return;
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("give")) {
            give(sender, args[1], args[2]);
            return;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("info")) {
            info(sender, args[1]);
            return;
        }
        sender.sendMessage("/shkpremium give <플레이어> <일> | info <플레이어>");
    }

    private OfflinePlayer target(CommandSender sender, String name) {
        OfflinePlayer target = plugin.getServer().getPlayerExact(name);
        if (target == null) {
            target = plugin.getServer().getOfflinePlayerIfCached(name);
        }
        if (target == null || !(target.isOnline() || target.hasPlayedBefore())) {
            sender.sendMessage("접속한 적 없는 플레이어입니다: " + name);
            return null;
        }
        return target;
    }

    private void give(CommandSender sender, String name, String daysText) {
        int days;
        try {
            days = Integer.parseInt(daysText);
        } catch (NumberFormatException e) {
            days = 0;
        }
        if (days < 1 || days > MAX_DAYS) {
            sender.sendMessage("기간은 1~" + MAX_DAYS + "일 정수여야 합니다.");
            return;
        }
        var target = target(sender, name);
        if (target == null) {
            return;
        }
        var id = target.getUniqueId();
        var length = Duration.ofDays(days);
        long now = status.now();
        tasks.run(id, c -> JdbcTransaction.run(c, tx -> storage.extend(tx, id, length, now)), expires -> {
            status.remember(id, expires);
            plugin.getLogger().info("프리미엄 지급: " + id + " +" + length.toDays() + "일 → " + status.until(expires)
                    + " (by " + sender.getName() + ")");
            sender.sendMessage(name + " 프리미엄 +" + length.toDays() + "일, 만료 " + status.until(expires));
            var online = plugin.getServer().getPlayer(id);
            if (online != null) {
                online.sendMessage(messages.get("premium.granted", "until", status.until(expires)));
            }
        }, () -> sender.sendMessage("프리미엄 지급 실패 (DB). 서버 로그를 확인하세요."));
    }

    private void info(CommandSender sender, String name) {
        var target = target(sender, name);
        if (target == null) {
            return;
        }
        var id = target.getUniqueId();
        tasks.run(id, c -> storage.expiresAt(c, id), expires -> {
            if (expires.isEmpty()) {
                sender.sendMessage(name + ": 프리미엄 기록 없음");
                return;
            }
            var active = expires.getAsLong() > status.now();
            sender.sendMessage(name + ": " + (active ? "프리미엄" : "만료") + ", 만료 " + status.until(expires.getAsLong()));
        }, () -> sender.sendMessage("조회 실패 (DB). 서버 로그를 확인하세요."));
    }
}
