package kr.shkworld.shktown.command.bank;

import kr.shkworld.shktown.core.bank.LedgerKind;
import kr.shkworld.shktown.core.bank.TransferRules;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.bank.BankStorage;
import kr.shkworld.shktown.service.bank.BankTransferService;
import kr.shkworld.shktown.service.bank.BankTransfers;
import kr.shkworld.shktown.service.bank.MoneyLedger;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;

/**
 * 은행 명령 (bank.md). 얇은 입구다: 판단은 {@link BankTransfers}·{@link BankTransferService}가 한다.
 * <ul>
 *   <li>{@code /송금 <플레이어> <금액>}, {@code /송금 확인}</li>
 *   <li>{@code /거래내역}</li>
 *   <li>{@code /shkbank balance <플레이어>}: 소지금 조회 (운영진, 접속하지 않은 플레이어도)</li>
 *   <li>{@code /shkbank pending}: 끝나지 않은 송금 (운영진)</li>
 *   <li>{@code /shkbank resolve <거래ID> deposited|refund <사유...>}: 보류 송금 해소. deposited는 MeowEco 기록으로 받는
 *       사람 입금을 확인했을 때(확정, 다시 입금하지 않음), refund는 입금되지 않았음을 확인했을 때(영수증 환불 후 취소).</li>
 *   <li>{@code /shkbank reward <플레이어> <금액> vote|admin <사유...>}: 장부에 남는 지급 (투표 보상 등, 콘솔·운영진).
 *       사유는 장부 메모와 관리 기록에 함께 남는다 (POL-101).</li>
 * </ul>
 */
public final class BankCommands implements CommandExecutor {
    public static final String ADMIN = "shktown.bank.admin";
    private static final int PENDING_LIMIT = 20;
    private static final long MAX_REWARD = 1_000_000_000L;

    private final JavaPlugin plugin;
    private final DataSource database;
    private final BankStorage storage;
    private final BankTransferService service;
    private final BankTransfers transfers;
    private final MoneyLedger ledger;
    private final Messages messages;
    private final kr.shkworld.shktown.service.audit.AdminAudit audit;

    public BankCommands(JavaPlugin plugin, DataSource database, BankStorage storage,
                        BankTransferService service, BankTransfers transfers, MoneyLedger ledger, Messages messages,
                        kr.shkworld.shktown.service.audit.AdminAudit audit) {
        this.audit = audit;
        this.plugin = plugin;
        this.database = database;
        this.storage = storage;
        this.service = service;
        this.transfers = transfers;
        this.ledger = ledger;
        this.messages = messages;
    }

    public void enable() {
        for (var name : List.of("송금", "거래내역", "shkbank")) {
            Objects.requireNonNull(plugin.getCommand(name), "plugin.yml에 없는 명령: " + name).setExecutor(this);
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equals("shkbank")) {
            admin(sender, args);
            return true;
        }
        if (!(sender instanceof Player player)) {
            messages.send(sender, "common.player-only");
            return true;
        }
        if (command.getName().equals("거래내역")) {
            transfers.history(player);
            return true;
        }
        if (args.length == 1 && args[0].equals("확인")) {
            transfers.confirm(player);
        } else if (args.length >= 1 && !args[0].isEmpty()) {
            // 화면의 금액 칸에 "5000 원"처럼 띄어 적거나 비워 두어도 금액으로 읽고, 못 읽으면 금액 안내를 보인다
            transfers.request(player, args[0], String.join(" ", List.of(args).subList(1, args.length)));
        } else {
            messages.send(player, "bank.transfer.usage", "command", label);
        }
        return true;
    }

    private void admin(CommandSender sender, String[] args) {
        if (!(sender instanceof Player) && !(sender instanceof ConsoleCommandSender) || !sender.hasPermission(ADMIN)) {
            messages.send(sender, "common.no-permission");
            return;
        }
        var actor = sender instanceof Player player ? player.getUniqueId() : null;
        if (args.length == 1 && args[0].equals("pending")) {
            async(sender, () -> {
                try (var c = database.getConnection()) {
                    return storage.pending(c, PENDING_LIMIT);
                }
            }, list -> {
                sender.sendMessage("끝나지 않은 송금 " + list.size() + "건 (최대 " + PENDING_LIMIT + "건 표시)");
                for (var pending : list) {
                    var t = pending.transfer();
                    sender.sendMessage(t.txId() + " " + t.sender() + " -> " + t.receiverName() + " " + t.amount()
                            + "원 (수수료 " + t.fee() + ") 보류=" + (pending.holdReason() == null ? "-" : pending.holdReason()));
                }
            });
            return;
        }
        if (args.length == 2 && args[0].equals("balance")) {
            var target = known(sender, args[1]);
            var economy = target == null ? null : economy(sender);
            if (economy != null) {
                sender.sendMessage(target.getName() + " 소지금: "
                        + kr.shkworld.shktown.core.common.Won.format((long) economy.getBalance(target)));
            }
            return;
        }
        if (args.length >= 4 && args[0].equals("resolve")) {
            var tx = parseId(args[1]);
            if (tx == null) {
                sender.sendMessage("거래 ID 형식이 아닙니다: " + args[1]);
                return;
            }
            var mode = args[2];
            if (!mode.equals("deposited") && !mode.equals("refund")) {
                sender.sendMessage("deposited 또는 refund를 쓰세요.");
                return;
            }
            var request = audit.request(sender, "bank.resolve", args, 3);
            if (request == null) {
                return;
            }
            var reason = request.reason();
            async(sender, () -> {
                try (var c = database.getConnection()) {
                    return mode.equals("deposited") ? service.resolveDeposited(c, tx, actor, reason)
                            : service.resolveRefund(c, tx, actor, reason);
                }
            }, result -> {
                sender.sendMessage("송금 해소 결과: " + result);
                if (result == BankTransferService.Resolution.DONE) {
                    // 해소는 서비스가 자기 트랜잭션으로 한다: 성공 직후 별도로 기록한다 (operations.md 8.2)
                    audit.recordAsync(request.done(null, tx.toString(), "보류 송금 해소", "보류", mode));
                }
            });
            return;
        }
        if (args.length >= 4 && args[0].equals("reward")) {
            // 사유가 빠지면 adjust 안에서 안내한다
            adjust(sender, args, false);
            return;
        }
        if (args.length >= 3 && args[0].equals("take")) {
            adjust(sender, args, true);
            return;
        }
        sender.sendMessage("/shkbank balance <플레이어> | pending | resolve <거래ID> deposited|refund <사유...> | reward <플레이어> <금액> vote|admin <사유...>"
                + " | take <플레이어> <금액> <사유...>");
    }

    /**
     * 장부에 남는 지급({@code reward})과 회수({@code take}, 소지금에서 뺀다. 부족하면 빼지 않는다).
     * Vault 입출금이 성공한 뒤 장부와 관리 기록을 쓴다.
     */
    private void adjust(CommandSender sender, String[] args, boolean take) {
        var target = known(sender, args[1]);
        if (target == null) {
            return;
        }
        var amount = TransferRules.parseAmount(args[2]);
        if (amount.isEmpty() || amount.get() <= 0 || amount.get() > MAX_REWARD) {
            sender.sendMessage("금액은 1~" + MAX_REWARD + " 정수여야 합니다.");
            return;
        }
        LedgerKind kind = take ? LedgerKind.ADMIN : switch (args[3]) {
            case "vote" -> LedgerKind.VOTE_REWARD;
            case "admin" -> LedgerKind.ADMIN;
            default -> null;
        };
        if (kind == null) {
            sender.sendMessage("종류는 vote 또는 admin입니다.");
            return;
        }
        var economy = economy(sender);
        if (economy == null) {
            return;
        }
        var request = audit.request(sender, take ? "bank.take" : "bank.reward", args, take ? 3 : 4);
        if (request == null) {
            return;
        }
        var memo = request.reason();
        long value = amount.get();
        double before = economy.getBalance(target);
        String verb = take ? "회수" : "지급";
        if (take && before < value) {
            sender.sendMessage("소지금이 부족해 회수하지 않았습니다: " + target.getName() + " "
                    + kr.shkworld.shktown.core.common.Won.format((long) before));
            return;
        }
        var work = ledger.begin(target.getUniqueId());
        boolean ok;
        try {
            ok = (take ? economy.withdrawPlayer(target, value) : economy.depositPlayer(target, value)).transactionSuccess();
        } catch (RuntimeException e) {
            ledger.abandon(work);
            plugin.getLogger().log(Level.WARNING, verb + " 중 예외 (입출금 여부 확인 필요): " + target.getUniqueId(), e);
            sender.sendMessage(verb + " 중 오류가 났습니다. 잔액을 확인하세요.");
            return;
        }
        if (!ok) {
            ledger.abandon(work);
            sender.sendMessage(verb + "하지 못했습니다.");
            return;
        }
        ledger.recordAfter(work, kind, BigDecimal.valueOf(take ? -value : value), null, memo);
        // Vault 입출금은 DB 트랜잭션 밖이라 직후 별도로 기록한다
        audit.recordAsync(request.done(target.getUniqueId(), target.getName(), "장부 " + verb + " " + value + "원 (" + kind + ")",
                kr.shkworld.shktown.core.common.Won.format((long) before),
                kr.shkworld.shktown.core.common.Won.format((long) economy.getBalance(target))));
        sender.sendMessage(verb + "했습니다: " + target.getName() + " " + value + "원 (" + kind + ")");
    }

    /** 접속한 적 있는 플레이어. 없으면 안내하고 null. */
    private org.bukkit.OfflinePlayer known(CommandSender sender, String name) {
        org.bukkit.OfflinePlayer target = plugin.getServer().getPlayerExact(name);
        if (target == null) {
            target = plugin.getServer().getOfflinePlayerIfCached(name);
        }
        if (target == null || !(target.isOnline() || target.hasPlayedBefore())) {
            sender.sendMessage("접속한 적 없는 플레이어입니다: " + name);
            return null;
        }
        return target;
    }

    /** 연결된 Vault 경제. 없으면 안내하고 null. */
    private Economy economy(CommandSender sender) {
        var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
        if (registration == null) {
            sender.sendMessage("Vault 경제에 연결되어 있지 않습니다.");
            return null;
        }
        return registration.getProvider();
    }

    private static UUID parseId(String text) {
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    @FunctionalInterface
    private interface Work<T> {
        T run() throws SQLException;
    }

    private <T> void async(CommandSender sender, Work<T> work, java.util.function.Consumer<T> done) {
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                var result = work.run();
                plugin.getServer().getScheduler().runTask(plugin, () -> done.accept(result));
            } catch (SQLException | RuntimeException e) {
                plugin.getLogger().log(Level.WARNING, "은행 관리 명령 실패", e);
                plugin.getServer().getScheduler().runTask(plugin, () -> sender.sendMessage("실패: " + e.getMessage()));
            }
        });
    }
}
