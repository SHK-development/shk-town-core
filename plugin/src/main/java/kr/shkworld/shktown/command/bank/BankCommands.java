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
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;

/**
 * 은행 명령 (bank.md). 얇은 입구다: 판단은 {@link BankTransfers}·{@link BankTransferService}가 한다.
 * <ul>
 *   <li>{@code /송금 <플레이어> <금액>}, {@code /송금 확인}</li>
 *   <li>{@code /거래내역}</li>
 *   <li>{@code /shkbank pending}: 끝나지 않은 송금 (운영진)</li>
 *   <li>{@code /shkbank resolve <거래ID> deposited|refund <사유...>}: 보류 송금 해소. deposited는 MeowEco 기록으로 받는
 *       사람 입금을 확인했을 때(확정, 다시 입금하지 않음), refund는 입금되지 않았음을 확인했을 때(영수증 환불 후 취소).</li>
 *   <li>{@code /shkbank reward <플레이어> <금액> vote|admin [메모...]}: 장부에 남는 지급 (투표 보상 등, 콘솔·운영진)</li>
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

    public BankCommands(JavaPlugin plugin, DataSource database, BankStorage storage,
                        BankTransferService service, BankTransfers transfers, MoneyLedger ledger, Messages messages) {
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
            sender.sendMessage(messages.get("common.player-only"));
            return true;
        }
        if (command.getName().equals("거래내역")) {
            transfers.history(player);
            return true;
        }
        if (args.length == 1 && args[0].equals("확인")) {
            transfers.confirm(player);
        } else if (args.length == 2) {
            transfers.request(player, args[0], args[1]);
        } else {
            player.sendMessage(messages.get("bank.transfer.usage", "command", label));
        }
        return true;
    }

    private void admin(CommandSender sender, String[] args) {
        if (!(sender instanceof Player) && !(sender instanceof ConsoleCommandSender) || !sender.hasPermission(ADMIN)) {
            sender.sendMessage(messages.get("common.no-permission"));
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
        if (args.length >= 4 && args[0].equals("resolve")) {
            var tx = parseId(args[1]);
            if (tx == null) {
                sender.sendMessage("거래 ID 형식이 아닙니다: " + args[1]);
                return;
            }
            var reason = String.join(" ", Arrays.copyOfRange(args, 3, args.length));
            var mode = args[2];
            if (!mode.equals("deposited") && !mode.equals("refund")) {
                sender.sendMessage("deposited 또는 refund를 쓰세요.");
                return;
            }
            async(sender, () -> {
                try (var c = database.getConnection()) {
                    return mode.equals("deposited") ? service.resolveDeposited(c, tx, actor, reason)
                            : service.resolveRefund(c, tx, actor, reason);
                }
            }, result -> {
                sender.sendMessage("송금 해소 결과: " + result);
                if (result == BankTransferService.Resolution.DONE) {
                    plugin.getLogger().warning("송금 운영진 해소: tx=" + tx + ", " + mode + ", by=" + sender.getName()
                            + ", 사유=" + reason);
                }
            });
            return;
        }
        if (args.length >= 4 && args[0].equals("reward")) {
            reward(sender, args);
            return;
        }
        sender.sendMessage("/shkbank pending | resolve <거래ID> deposited|refund <사유...> | reward <플레이어> <금액> vote|admin [메모...]");
    }

    /** 장부에 남는 지급. Vault 입금 성공 뒤 장부를 쓴다. */
    private void reward(CommandSender sender, String[] args) {
        org.bukkit.OfflinePlayer target = plugin.getServer().getPlayerExact(args[1]);
        if (target == null) {
            target = plugin.getServer().getOfflinePlayerIfCached(args[1]);
        }
        if (target == null || !(target.isOnline() || target.hasPlayedBefore())) {
            sender.sendMessage("접속한 적 없는 플레이어입니다: " + args[1]);
            return;
        }
        var amount = TransferRules.parseAmount(args[2]);
        if (amount.isEmpty() || amount.get() <= 0 || amount.get() > MAX_REWARD) {
            sender.sendMessage("금액은 1~" + MAX_REWARD + " 정수여야 합니다.");
            return;
        }
        LedgerKind kind = switch (args[3]) {
            case "vote" -> LedgerKind.VOTE_REWARD;
            case "admin" -> LedgerKind.ADMIN;
            default -> null;
        };
        if (kind == null) {
            sender.sendMessage("종류는 vote 또는 admin입니다.");
            return;
        }
        var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
        if (registration == null) {
            sender.sendMessage("Vault 경제에 연결되어 있지 않습니다.");
            return;
        }
        var memo = args.length > 4 ? String.join(" ", Arrays.copyOfRange(args, 4, args.length)) : null;
        var work = ledger.begin(target.getUniqueId());
        boolean ok;
        try {
            ok = registration.getProvider().depositPlayer(target, amount.get()).transactionSuccess();
        } catch (RuntimeException e) {
            ledger.abandon(work);
            plugin.getLogger().log(Level.WARNING, "지급 중 예외 (입금 여부 확인 필요): " + target.getUniqueId(), e);
            sender.sendMessage("지급 중 오류가 났습니다. 잔액을 확인하세요.");
            return;
        }
        if (!ok) {
            ledger.abandon(work);
            sender.sendMessage("지급하지 못했습니다.");
            return;
        }
        ledger.recordAfter(work, kind, BigDecimal.valueOf(amount.get()), null, memo);
        plugin.getLogger().info("장부 지급: " + target.getName() + " " + amount.get() + "원 " + kind + " by "
                + sender.getName() + (memo == null ? "" : " (" + memo + ")"));
        sender.sendMessage("지급했습니다: " + target.getName() + " " + amount.get() + "원 (" + kind + ")");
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
