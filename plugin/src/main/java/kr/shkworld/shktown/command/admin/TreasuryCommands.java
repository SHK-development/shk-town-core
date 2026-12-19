package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.core.treasury.TreasuryTypes;
import kr.shkworld.shktown.core.treasury.TreasuryTypes.Kind;
import kr.shkworld.shktown.listener.treasury.DeficitAlerts;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.treasury.TreasuryStorage;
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
import java.util.logging.Level;

/**
 * {@code /shktreasury} 운영진 명령 (S14): 국고·기관 계정 조회, 기관 계정 개설, 계정 간 이체, 수동 보정.
 * 수동 보정(deposit/withdraw)은 Core 장부만 바꾸며 MeowEco 잔액은 건드리지 않는다. 모든 변경은 행위자와 사유(필수)가
 * 장부에 남는다. 콘솔과 플레이어만 쓸 수 있다.
 */
public final class TreasuryCommands implements CommandExecutor {
    public static final String ADMIN = "shktown.treasury.admin";
    private static final int LOG_DEFAULT = 10;
    private static final int LOG_MAX = 50;

    private final JavaPlugin plugin;
    private final DataSource database;
    private final TreasuryStorage storage;
    private final kr.shkworld.shktown.persistence.treasury.ShopPurchaseStorage purchases;
    private final DeficitAlerts alerts;
    private final kr.shkworld.shktown.service.audit.AdminAudit audit;

    public TreasuryCommands(JavaPlugin plugin, DataSource database, TreasuryStorage storage,
                            kr.shkworld.shktown.persistence.treasury.ShopPurchaseStorage purchases,
                            DeficitAlerts alerts, kr.shkworld.shktown.service.audit.AdminAudit audit) {
        this.audit = audit;
        this.plugin = plugin;
        this.database = database;
        this.storage = storage;
        this.purchases = purchases;
        this.alerts = alerts;
    }

    public void enable() {
        Objects.requireNonNull(plugin.getCommand("shktreasury")).setExecutor(this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player) && !(sender instanceof ConsoleCommandSender)) {
            sender.sendMessage("콘솔 또는 플레이어만 사용할 수 있습니다.");
            return true;
        }
        if (!sender.hasPermission(ADMIN)) {
            sender.sendMessage("권한이 없습니다.");
            return true;
        }
        if (args.length == 0) {
            return false;
        }
        var actor = (sender instanceof Player p ? "admin:" + p.getUniqueId() + ":" + p.getName() : "console");
        try {
            switch (args[0].toLowerCase()) {
                case "status" -> {
                    return args.length == 1 && run(sender, () -> status());
                }
                case "shop" -> {
                    return args.length == 1 && run(sender, () -> shop());
                }
                case "log" -> {
                    var account = args.length >= 2 ? args[1] : null;
                    int limit = args.length >= 3 ? parseLimit(args[2]) : LOG_DEFAULT;
                    return account != null && args.length <= 3 && TreasuryTypes.validAccountId(account)
                            && run(sender, () -> log(account, limit));
                }
                case "open" -> {
                    // open <계정ID> <이름> <사유...>: 이름은 한 단어 (띄어쓰기는 _ 로)
                    if (args.length < 3 || !TreasuryTypes.validAccountId(args[1])) {
                        return false;
                    }
                    var request = audit.request(sender, "treasury.open", args, 3);
                    if (request == null) {
                        return true;
                    }
                    var id = args[1];
                    var name = args[2].replace('_', ' ');
                    return run(sender, () -> open(request, id, name));
                }
                case "deposit", "withdraw" -> {
                    if (args.length < 4 || !TreasuryTypes.validAccountId(args[1])) {
                        return false;
                    }
                    long amount = parseAmount(args[2]);
                    boolean in = args[0].equalsIgnoreCase("deposit");
                    var request = audit.request(sender, in ? "treasury.deposit" : "treasury.withdraw", args, 3);
                    if (request == null) {
                        return true;
                    }
                    return run(sender, () -> adjust(actor, args[1], in ? amount : -amount, request));
                }
                case "transfer" -> {
                    if (args.length < 5 || !TreasuryTypes.validAccountId(args[1])
                            || !TreasuryTypes.validAccountId(args[2]) || args[1].equals(args[2])) {
                        return false;
                    }
                    long amount = parseAmount(args[3]);
                    var request = audit.request(sender, "treasury.transfer", args, 4);
                    if (request == null) {
                        return true;
                    }
                    return run(sender, () -> transfer(actor, args[1], args[2], amount, request));
                }
                default -> {
                    return false;
                }
            }
        } catch (NumberFormatException e) {
            sender.sendMessage("금액은 1 이상의 정수여야 합니다.");
            return true;
        }
    }

    private interface Job {
        List<String> run() throws SQLException;
    }

    /** DB 작업은 비동기로, 출력은 메인 스레드에서 한다. */
    private boolean run(CommandSender sender, Job job) {
        var scheduler = plugin.getServer().getScheduler();
        kr.shkworld.shktown.task.PlayerTasks.background(plugin, () -> {
            List<String> output;
            try {
                output = job.run();
            } catch (SQLException | RuntimeException e) {
                plugin.getLogger().log(Level.SEVERE, "/shktreasury 처리 실패", e);
                output = List.of("처리하지 못했습니다. 서버 로그를 확인하세요.");
            }
            var lines = output;
            scheduler.runTask(plugin, () -> lines.forEach(sender::sendMessage));
        });
        return true;
    }

    private List<String> status() throws SQLException {
        try (var c = database.getConnection()) {
            var lines = new ArrayList<String>();
            lines.add("국고·기관 계정:");
            for (var account : storage.list(c)) {
                lines.add(" " + account.id() + " (" + account.name() + "): " + account.balance());
            }
            return lines;
        }
    }

    private List<String> shop() throws SQLException {
        try (var c = database.getConnection()) {
            var lines = new ArrayList<String>();
            lines.add("재고 상점 미정산 구매액 (주 시작일 월요일, 끝난 주는 1시간 안에 국고 반영):");
            for (var week : purchases.unsettled(c)) {
                lines.add(" " + week.start() + ": " + week.bought());
            }
            return lines;
        }
    }

    private List<String> log(String account, int limit) throws SQLException {
        try (var c = database.getConnection()) {
            if (storage.find(c, account).isEmpty()) {
                return List.of("없는 계정입니다: " + account);
            }
            var lines = new ArrayList<String>();
            lines.add(account + " 최근 " + limit + "건:");
            for (var e : storage.recent(c, account, limit)) {
                lines.add(" #" + e.id() + " " + Instant.ofEpochMilli(e.createdAt()) + " " + e.kind() + " "
                        + (e.delta() > 0 ? "+" : "") + e.delta() + " → " + e.balanceAfter()
                        + " [" + e.actor() + "]" + (e.note() == null ? "" : " " + e.note()));
            }
            return lines;
        }
    }

    private List<String> open(kr.shkworld.shktown.service.audit.AdminAudit.Request request, String id, String name) throws SQLException {
        boolean created = JdbcTransaction.run(database, c -> {
            boolean made = storage.ensureAccount(c, id, name, System.currentTimeMillis());
            if (made) {
                audit.record(c, request.done(null, id, "기관 계정 개설 (" + name + ")", null, "0"));
            }
            return made;
        });
        return List.of(created ? "계정을 만들었습니다: " + id + " (" + name + ")" : "이미 있는 계정입니다: " + id);
    }

    private List<String> adjust(String actor, String account, long delta, kr.shkworld.shktown.service.audit.AdminAudit.Request request)
            throws SQLException {
        var reason = request.reason();
        var result = JdbcTransaction.run(database, c -> {
            var changed = delta > 0
                    ? storage.deposit(c, account, delta, Kind.ADJUST, null, actor, reason, System.currentTimeMillis())
                    : storage.withdraw(c, account, -delta, Kind.ADJUST, null, actor, reason, System.currentTimeMillis());
            if (changed.applied()) {
                audit.record(c, request.done(null, account, "국고 수동 보정 " + (delta > 0 ? "+" : "") + delta,
                        String.valueOf(changed.balanceAfter() - delta), String.valueOf(changed.balanceAfter())));
            }
            return changed;
        });
        alert(account, result, delta);
        return List.of(describe(result));
    }

    private List<String> transfer(String actor, String from, String to, long amount, kr.shkworld.shktown.service.audit.AdminAudit.Request request)
            throws SQLException {
        var reason = request.reason();
        var result = JdbcTransaction.run(database, c -> {
            var changed = storage.transfer(c, from, to, amount, null, actor, reason, System.currentTimeMillis());
            if (changed.applied()) {
                audit.record(c, request.done(null, from, "계정 이체 " + from + " → " + to + " " + amount,
                        String.valueOf(changed.balanceAfter() + amount), String.valueOf(changed.balanceAfter())));
            }
            return changed;
        });
        alert(from, result, -amount);
        return List.of(describe(result));
    }

    /** 비동기 작업에서 부른다: 알림은 메인 스레드로 넘긴다. */
    private void alert(String account, TreasuryTypes.Result result, long delta) {
        if (result.applied()) {
            plugin.getServer().getScheduler().runTask(plugin,
                    () -> alerts.changed(account, result.balanceAfter(), delta));
        }
    }

    private static String describe(TreasuryTypes.Result result) {
        return switch (result.outcome()) {
            case APPLIED -> "반영했습니다. 잔액 " + result.balanceAfter();
            case NO_ACCOUNT -> "없는 계정입니다.";
            case DUPLICATE -> "이미 반영된 요청입니다.";
        };
    }

    private static long parseAmount(String text) {
        long amount = Long.parseLong(text);
        if (amount <= 0) {
            throw new NumberFormatException(text);
        }
        return amount;
    }

    private static int parseLimit(String text) {
        try {
            return Math.max(1, Math.min(LOG_MAX, Integer.parseInt(text)));
        } catch (NumberFormatException e) {
            return LOG_DEFAULT;
        }
    }
}
