package kr.shkworld.shktown.command.credit;

import kr.shkworld.shktown.core.credit.CreditTypes;
import kr.shkworld.shktown.core.credit.CreditTypes.Kind;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.credit.CreditStorage;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;

/**
 * {@code /크레딧} (본인 잔액)과 {@code /shkcredit} (운영진 지급·회수·조회). 충전(결제) 연동 전까지 크레딧을 만드는
 * 유일한 경로는 운영진 지급이며, 모든 변경은 행위자와 사유(필수)가 장부에 남는다.
 */
public final class CreditCommands implements CommandExecutor {
    public static final String ADMIN = "shktown.credit.admin";
    private static final int LOG_LIMIT = 10;
    private static final long MAX_AMOUNT = 1_000_000_000L;

    private final JavaPlugin plugin;
    private final DataSource database;
    private final CreditStorage storage;
    private final Messages messages;
    private final kr.shkworld.shktown.service.audit.AdminAudit audit;

    public CreditCommands(JavaPlugin plugin, DataSource database, CreditStorage storage, Messages messages,
                          kr.shkworld.shktown.service.audit.AdminAudit audit) {
        this.audit = audit;
        this.plugin = plugin;
        this.database = database;
        this.storage = storage;
        this.messages = messages;
    }

    public void enable() {
        Objects.requireNonNull(plugin.getCommand("크레딧"), "plugin.yml에 없는 명령: 크레딧").setExecutor(this);
        Objects.requireNonNull(plugin.getCommand("shkcredit"), "plugin.yml에 없는 명령: shkcredit").setExecutor(this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equals("크레딧")) {
            return showBalance(sender, args);
        }
        if (!(sender instanceof Player) && !(sender instanceof ConsoleCommandSender) || !sender.hasPermission(ADMIN)) {
            sender.sendMessage("권한이 없습니다.");
            return true;
        }
        if (args.length < 2) {
            return false;
        }
        var action = args[0].toLowerCase();
        UUID target = resolve(args[1]);
        if (target == null) {
            sender.sendMessage("서버에 접속한 적이 없는 플레이어입니다: " + args[1]);
            return true;
        }
        var name = args[1];
        if (action.equals("status") && args.length == 2) {
            return run(sender, () -> status(target, name));
        }
        if ((action.equals("give") || action.equals("take")) && args.length >= 4) {
            long amount = parseAmount(args[2]);
            if (amount <= 0) {
                sender.sendMessage("금액은 1~" + MAX_AMOUNT + " 사이의 정수여야 합니다.");
                return true;
            }
            var request = audit.request(sender, "credit." + action, args, 3);
            if (request == null) {
                return true;
            }
            var actor = sender instanceof Player p ? "admin:" + p.getUniqueId() : "console";
            return run(sender, () -> change(actor, target, name, action.equals("give"), amount, request));
        }
        return false;
    }

    private boolean showBalance(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(messages.get("common.player-only"));
            return true;
        }
        if (args.length != 0) {
            return false;
        }
        var id = player.getUniqueId();
        var scheduler = plugin.getServer().getScheduler();
        kr.shkworld.shktown.task.PlayerTasks.background(plugin, () -> {
            net.kyori.adventure.text.Component reply;
            try (var c = database.getConnection()) {
                // 카드 사용 문구와 같은 천 단위 쉼표 (L4-19)
                reply = messages.get("credit.balance", "balance", String.format("%,d", storage.balance(c, id)));
            } catch (SQLException | RuntimeException e) {
                plugin.getLogger().log(Level.WARNING, "크레딧 조회 실패: " + id, e);
                reply = messages.get("credit.unavailable");
            }
            var line = reply;
            scheduler.runTask(plugin, () -> player.sendMessage(line));
        });
        return true;
    }

    private UUID resolve(String name) {
        var online = plugin.getServer().getPlayerExact(name);
        if (online != null) {
            return online.getUniqueId();
        }
        var cached = plugin.getServer().getOfflinePlayerIfCached(name);
        return cached == null ? null : cached.getUniqueId();
    }

    private interface Job {
        List<String> run() throws SQLException;
    }

    private boolean run(CommandSender sender, Job job) {
        var scheduler = plugin.getServer().getScheduler();
        kr.shkworld.shktown.task.PlayerTasks.background(plugin, () -> {
            List<String> output;
            try {
                output = job.run();
            } catch (SQLException | RuntimeException e) {
                plugin.getLogger().log(Level.SEVERE, "/shkcredit 처리 실패", e);
                output = List.of("처리하지 못했습니다. 서버 로그를 확인하세요.");
            }
            var lines = output;
            scheduler.runTask(plugin, () -> lines.forEach(sender::sendMessage));
        });
        return true;
    }

    private List<String> status(UUID target, String name) throws SQLException {
        try (var c = database.getConnection()) {
            var lines = new ArrayList<String>();
            lines.add(name + " 크레딧: " + storage.balance(c, target) + " CD");
            for (var e : storage.recent(c, target, LOG_LIMIT)) {
                lines.add(" #" + e.id() + " " + Instant.ofEpochMilli(e.createdAt()) + " " + e.kind() + " "
                        + (e.delta() > 0 ? "+" : "") + e.delta() + " → " + e.balanceAfter()
                        + " [" + e.actor() + "]" + (e.note() == null ? "" : " " + e.note()));
            }
            return lines;
        }
    }

    private List<String> change(String actor, UUID target, String name, boolean give, long amount,
                                kr.shkworld.shktown.service.audit.AdminAudit.Request request) throws SQLException {
        var reason = request.reason();
        var result = JdbcTransaction.run(database, c -> {
            var changed = give
                    ? storage.grant(c, target, amount, Kind.GRANT, null, actor, reason, System.currentTimeMillis())
                    : storage.spend(c, target, amount, Kind.ADJUST, null, actor, reason, System.currentTimeMillis());
            if (changed.applied()) {
                // 전 값은 반영된 잔액에서 거꾸로 구한다: 따로 읽으면 잠금 없이 읽어 동시 변경과 어긋날 수 있다
                long before = give ? changed.balance() - amount : changed.balance() + amount;
                audit.record(c, request.done(target, name, (give ? "크레딧 지급 " : "크레딧 회수 ") + amount + " CD",
                        before + " CD", changed.balance() + " CD"));
            }
            return changed;
        });
        return List.of(result.outcome() == CreditTypes.Outcome.INSUFFICIENT
                ? name + "의 잔액이 부족합니다 (" + result.balance() + " CD)."
                : name + " 반영했습니다. 잔액 " + result.balance() + " CD");
    }

    private static long parseAmount(String text) {
        try {
            long amount = Long.parseLong(text);
            return amount <= MAX_AMOUNT ? amount : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
