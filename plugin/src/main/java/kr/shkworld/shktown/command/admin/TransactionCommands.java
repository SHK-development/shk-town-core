package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.core.economy.EconomyTypes.EventRow;
import kr.shkworld.shktown.core.economy.EconomyTypes.TransactionRow;
import kr.shkworld.shktown.core.economy.Actor;
import kr.shkworld.shktown.core.economy.Actor.Capability;
import kr.shkworld.shktown.service.economy.TransactionRecoveryService;
import kr.shkworld.shktown.service.economy.TransactionRecoveryService.Resolution;
import kr.shkworld.shktown.service.license.PromotionRecovery;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;

/**
 * {@code /shktx} 관리자 명령 (economy.md 8.7). 얇은 입구다: 인자를 해석하고 행위자·권한을 만들어 서비스를
 * 비동기로 부른 뒤 결과를 메인 스레드에서 출력한다. 판단·권한 검사는 서비스가 한다.
 * 콘솔과 플레이어만 쓸 수 있다 (명령 블록·RCON 등은 거부).
 */
public final class TransactionCommands implements CommandExecutor, Listener {
    public static final String INSPECT = "shktown.economy.inspect";
    public static final String RESOLVE = "shktown.economy.resolve";
    public static final String RESOLVE_PROMOTE = "shktown.economy.resolve.promote";
    private static final int PENDING_LIMIT = 20;

    private final JavaPlugin plugin;
    private final TransactionRecoveryService recovery;
    private final PromotionRecovery promotions;
    private final kr.shkworld.shktown.service.audit.AdminAudit audit;

    public TransactionCommands(JavaPlugin plugin, TransactionRecoveryService recovery, PromotionRecovery promotions,
                               kr.shkworld.shktown.service.audit.AdminAudit audit) {
        this.audit = audit;
        this.plugin = plugin;
        this.recovery = recovery;
        this.promotions = promotions;
    }

    public void enable() {
        Objects.requireNonNull(plugin.getCommand("shktx")).setExecutor(this);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        var actor = actor(sender);
        if (actor == null) {
            sender.sendMessage("콘솔 또는 플레이어만 사용할 수 있습니다.");
            return true;
        }
        if (args.length == 0) {
            return false;
        }
        switch (args[0].toLowerCase()) {
            case "pending" -> {
                if (args.length != 1) {
                    return false;
                }
                async(sender, () -> pending(actor));
            }
            case "inspect" -> {
                var tx = args.length == 2 ? txId(args[1]) : null;
                if (tx == null) {
                    return false;
                }
                async(sender, () -> inspect(actor, tx));
            }
            case "cancel" -> {
                var tx = args.length >= 3 ? txId(args[1]) : null;
                if (tx == null) {
                    return false;
                }
                boolean compensated = args[2].equalsIgnoreCase("compensated");
                var request = audit.request(sender, "tx.cancel", args, compensated ? 3 : 2);
                if (request == null) {
                    return true;
                }
                async(sender, () -> audited(request, tx, compensated ? "보상 완료로 취소" : "취소",
                        recovery.cancel(actor, tx, compensated, request.reason())));
            }
            case "promote" -> {
                var tx = args.length >= 4 ? txId(args[1]) : null;
                if (tx == null) {
                    return false;
                }
                boolean settled = args[2].equalsIgnoreCase("materials_settled");
                var request = audit.request(sender, "tx.promote", args, settled ? 3 : 2);
                if (request == null) {
                    return true;
                }
                async(sender, () -> audited(request, tx, settled ? "재료 정산 확인 후 승급 확정" : "승급 확정",
                        promotions.promote(actor, tx, settled, request.reason())));
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    /** 권한 있는 운영진 접속 시 처리 대기 건수 한 줄 (ECONOMY-DEC-009). */
    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        var player = event.getPlayer();
        if (!player.hasPermission(INSPECT)) {
            return;
        }
        var id = player.getUniqueId();
        kr.shkworld.shktown.task.PlayerTasks.background(plugin, () -> {
            int count;
            try {
                count = recovery.countPending();
            } catch (SQLException | RuntimeException e) {
                plugin.getLogger().log(Level.WARNING, "처리 대기 경제 거래 건수 조회 실패", e);
                return;
            }
            if (count > 0 && plugin.isEnabled()) {
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    var online = plugin.getServer().getPlayer(id);
                    if (online != null) {
                        online.sendMessage("[SHK] 처리 대기 경제 거래 " + count + "건 (/shktx pending)");
                    }
                });
            }
        });
    }

    @FunctionalInterface
    private interface Job {
        List<String> run() throws SQLException;
    }

    private void async(CommandSender sender, Job job) {
        var scheduler = plugin.getServer().getScheduler();
        kr.shkworld.shktown.task.PlayerTasks.background(plugin, () -> {
            List<String> lines;
            try {
                lines = job.run();
            } catch (SecurityException e) {
                lines = List.of(e.getMessage());
            } catch (SQLException | RuntimeException e) {
                plugin.getLogger().log(Level.SEVERE, "경제 거래 관리 명령 실패", e);
                lines = List.of("처리하지 못했습니다 (DB 오류). 서버 로그를 확인하세요.");
            }
            var output = lines;
            if (plugin.isEnabled()) {
                scheduler.runTask(plugin, () -> output.forEach(sender::sendMessage));
            }
        });
    }

    private List<String> pending(Actor actor) throws SQLException {
        var rows = recovery.pending(actor, PENDING_LIMIT);
        if (rows.isEmpty()) {
            return List.of("처리 대기 경제 거래가 없습니다.");
        }
        var lines = new ArrayList<String>();
        restricted(lines);
        lines.add("처리 대기 경제 거래 " + rows.size() + "건 (최대 " + PENDING_LIMIT + ", 오래된 순)");
        rows.forEach(row -> lines.add(summary(row)));
        return lines;
    }

    /** S9 D2: 검증되지 않은 MeowEco 버전이면 조회 결과 앞에 경고를 붙인다 (영수증 상태 해석을 신뢰하지 않음). */
    private void restricted(List<String> lines) {
        if (!recovery.receiptsVerified()) {
            lines.add("[제한 모드] MeowEco 버전이 " + kr.shkworld.shktown.integration.meoweco.MeowEcoReceiptPayments.SUPPORTED_VERSION
                    + "이 아닙니다. 영수증 상태를 신뢰하지 말고, 취소·승급 확정은 검증된 버전으로 되돌린 뒤 하세요.");
        }
    }

    private List<String> inspect(Actor actor, UUID tx) throws SQLException {
        var found = recovery.inspect(actor, tx);
        if (found.isEmpty()) {
            return List.of("거래가 없습니다: " + tx);
        }
        var inspection = found.get();
        var row = inspection.row();
        var lines = new ArrayList<String>();
        restricted(lines);
        lines.add(summary(row));
        lines.add("  생성 " + row.createdAt() + " / 갱신 " + row.updatedAt() + " (UTC)"
                + (inspection.inFlight() ? " / 이 서버에서 처리 중" : ""));
        lines.add("  현재 영수증: " + inspection.receipt().state() + " (원문 " + inspection.receipt().raw() + ")");
        lines.add("  params: " + row.params());
        for (EventRow e : inspection.events()) {
            lines.add("  #" + e.seq() + " " + e.createdAt() + " " + e.eventType() + " " + e.outcome()
                    + (e.toState() == null ? "" : " → " + e.toState())
                    + (e.receiptState() == null ? "" : " 영수증=" + e.receiptState())
                    + " by " + e.actorType() + (e.actorId() == null ? "" : " " + e.actorId())
                    + (e.note() == null ? "" : " | " + e.note()));
        }
        return lines;
    }

    /** 처리는 복구 서비스가 자기 트랜잭션으로 한다: 완료된 뒤 별도로 기록한다 (operations.md 8.2). */
    private List<String> audited(kr.shkworld.shktown.service.audit.AdminAudit.Request request, UUID tx, String detail, Resolution resolution) {
        if (resolution instanceof Resolution.Done done) {
            var row = done.after();
            audit.recordAsync(request.done(row.playerId(), tx.toString(), row.txType() + " " + detail, "처리 대기",
                    String.valueOf(row.state())));
        }
        return resolution(resolution);
    }

    private static List<String> resolution(Resolution resolution) {
        return switch (resolution) {
            case Resolution.Done done -> List.of("완료: " + summary(done.after()));
            case Resolution.Refused refused -> List.of("거부: " + refused.reason());
        };
    }

    private static String summary(TransactionRow row) {
        return row.txId() + " " + row.txType() + " " + row.scopeKey() + " player=" + row.playerId()
                + (row.amount() == null ? "" : " " + row.amount().stripTrailingZeros().toPlainString() + " " + row.currency())
                + " " + row.state() + (row.holdReason() == null ? "" : " 보류=" + row.holdReason());
    }

    private static Actor actor(CommandSender sender) {
        if (sender instanceof ConsoleCommandSender) {
            return Actor.console();
        }
        if (sender instanceof Player player) {
            var granted = EnumSet.noneOf(Capability.class);
            if (player.hasPermission(INSPECT)) {
                granted.add(Capability.INSPECT);
            }
            if (player.hasPermission(RESOLVE)) {
                granted.add(Capability.RESOLVE);
            }
            if (player.hasPermission(RESOLVE_PROMOTE)) {
                granted.add(Capability.RESOLVE_PROMOTE);
            }
            return Actor.admin(player.getUniqueId(), granted);
        }
        return null;
    }

    /** 전체 UUID만 받는다 (축약 ID는 오조작 위험). */
    private static UUID txId(String value) {
        try {
            var id = UUID.fromString(value);
            return id.toString().equalsIgnoreCase(value) ? id : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

}
