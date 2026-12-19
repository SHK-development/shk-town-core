package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.core.economy.Actor;
import kr.shkworld.shktown.core.economy.Actor.Capability;
import kr.shkworld.shktown.core.market.MarketPermissions;
import kr.shkworld.shktown.core.market.MarketProtection;
import kr.shkworld.shktown.service.market.ShopBreaker;
import kr.shkworld.shktown.service.market.ShopBreaker.Result;
import kr.shkworld.shktown.persistence.market.ShopBreakerRepository;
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
import java.util.logging.Level;

/**
 * {@code /shkmarket} 관리자 명령 (market.md 8). 얇은 입구: 인자 해석, 행위자·권한 구성, 서비스 비동기 호출, 메인
 * 스레드 출력. 권한·사유·상태 조건은 {@link ShopBreaker}가 검사한다. 보호 기능 자체의 정상화는 명령으로 할 수 없다.
 */
public final class MarketCommands implements CommandExecutor, Listener {
    private final JavaPlugin plugin;
    private final ShopBreaker breaker;
    private final MarketProtection protection;
    private final kr.shkworld.shktown.service.audit.AdminAudit audit;

    public MarketCommands(JavaPlugin plugin, ShopBreaker breaker, MarketProtection protection, kr.shkworld.shktown.service.audit.AdminAudit audit) {
        this.audit = audit;
        this.plugin = plugin;
        this.breaker = breaker;
        this.protection = protection;
    }

    public void enable() {
        Objects.requireNonNull(plugin.getCommand("shkmarket")).setExecutor(this);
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
            case "status" -> {
                if (args.length != 1) {
                    return false;
                }
                async(sender, () -> status(actor));
            }
            case "reset" -> {
                if (args.length < 3) {
                    return false;
                }
                long version;
                try {
                    version = Long.parseLong(args[1]);
                } catch (NumberFormatException e) {
                    return false;
                }
                var request = audit.request(sender, "market.reset", args, 2);
                if (request == null) {
                    return true;
                }
                async(sender, () -> audited(request, "상점 거래 차단 해제", breaker.reset(actor, version,
                        request.reason())));
            }
            case "trip" -> {
                if (args.length < 2) {
                    return false;
                }
                var request = audit.request(sender, "market.trip", args, 1);
                if (request == null) {
                    return true;
                }
                async(sender, () -> audited(request, "상점 거래 수동 차단", breaker.manualTrip(actor,
                        request.reason())));
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    /** 조회 권한자에게 접속 시 차단·보호 이상 한 줄 (메모리 상태만 사용, DB 조회 없음). */
    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        var player = event.getPlayer();
        if (!player.hasPermission(MarketPermissions.INSPECT)) {
            return;
        }
        if (!protection.healthy()) {
            player.sendMessage("[SHK] 상점 보호 기능 비정상: " + protection.failure() + " (/shkmarket status)");
        } else if (protection.guarding() && !breaker.allowsTrades()) {
            player.sendMessage("[SHK] 상점 거래 차단 중 (/shkmarket status)");
        }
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
                plugin.getLogger().log(Level.SEVERE, "상점 차단기 명령 실패", e);
                lines = List.of("처리하지 못했습니다 (DB 오류). 서버 로그를 확인하세요.");
            }
            var output = lines;
            if (plugin.isEnabled()) {
                scheduler.runTask(plugin, () -> output.forEach(sender::sendMessage));
            }
        });
    }

    private List<String> status(Actor actor) throws SQLException {
        var status = breaker.status(actor);
        var memory = status.memory();
        var lines = new ArrayList<String>();
        lines.add("상점 보호: " + protection.status() + (protection.failure() == null ? "" : " (" + protection.failure() + ")"));
        lines.add("거래 허용: " + (protection.guarding() && memory.allowsTrades() ? "예" : "아니오")
                + " / 메모리 " + (memory.loaded() ? memory.state() + " v" + memory.version() : "DB 미확인(차단)")
                + (memory.pending() == null ? "" : " / DB 기록 대기 차단 " + memory.pending().tripId()));
        status.database().ifPresentOrElse(
                row -> lines.add("DB: " + row.state() + " v" + row.version() + " 갱신 " + row.updatedAt()
                        + (row.reason() == null ? "" : " | " + row.reason())),
                () -> lines.add("DB: 연결 없음 또는 행 없음"));
        if (status.markerPresent()) {
            lines.add("로컬 차단 표식 있음 (DB 기록 전 차단)");
        }
        for (var e : status.events()) {
            lines.add("  #" + e.seq() + " " + e.createdAt() + " " + e.eventType() + " by " + e.actorType()
                    + (e.actorId() == null ? "" : " " + e.actorId()) + (e.note() == null ? "" : " | " + e.note()));
        }
        if (memory.loaded() && memory.state() == ShopBreakerRepository.State.BLOCKED) {
            lines.add("해제: /shkmarket reset " + memory.version() + " <사유> (원인 확인·보정 후)");
        }
        return lines;
    }

    /** 차단기는 자기 트랜잭션으로 상태를 바꾼다: 반영된 뒤 별도로 기록한다 (operations.md 8.2). */
    private List<String> audited(kr.shkworld.shktown.service.audit.AdminAudit.Request request, String detail, Result result) {
        if (result instanceof ShopBreaker.Done done) {
            audit.recordAsync(request.done(null, "shop-breaker", detail, null,
                    done.after().state() + " v" + done.after().version()));
        }
        return lines(result);
    }

    private static List<String> lines(Result result) {
        return switch (result) {
            case ShopBreaker.Done done -> List.of(done.message() + " (v" + done.after().version() + ")");
            case ShopBreaker.Refused refused -> List.of("거부: " + refused.reason());
        };
    }

    private static Actor actor(CommandSender sender) {
        if (sender instanceof ConsoleCommandSender) {
            return Actor.console();
        }
        if (sender instanceof Player player) {
            var granted = EnumSet.noneOf(Capability.class);
            if (player.hasPermission(MarketPermissions.INSPECT)) {
                granted.add(Capability.MARKET_INSPECT);
            }
            if (player.hasPermission(MarketPermissions.RESET)) {
                granted.add(Capability.MARKET_RESET);
            }
            return Actor.admin(player.getUniqueId(), granted);
        }
        return null;
    }
}
