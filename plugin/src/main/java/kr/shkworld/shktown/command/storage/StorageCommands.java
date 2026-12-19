package kr.shkworld.shktown.command.storage;

import kr.shkworld.shktown.core.storage.StoragePrices;
import kr.shkworld.shktown.core.storage.StorageSite;
import kr.shkworld.shktown.listener.storage.StoragePurchaseMenu;
import kr.shkworld.shktown.listener.storage.StorageSessions;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.storage.StorageBoxStorage;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;

/**
 * {@code /shkstorage} (콘솔·운영진). 플레이어가 원격으로 창고를 열 수 없도록 일반 명령은 두지 않는다: 창고지기
 * NPC가 콘솔 명령으로 {@code open}·{@code expand}를 실행한다.
 */
public final class StorageCommands implements CommandExecutor {
    public static final String ADMIN = "shktown.storage.admin";

    private final JavaPlugin plugin;
    private final DataSource database;
    private final StorageBoxStorage boxes;
    private final StorageSessions sessions;
    private final StoragePurchaseMenu menu;
    private final kr.shkworld.shktown.service.audit.AdminAudit audit;

    public StorageCommands(JavaPlugin plugin, DataSource database, StorageBoxStorage boxes, StorageSessions sessions,
                           StoragePurchaseMenu menu, kr.shkworld.shktown.service.audit.AdminAudit audit) {
        this.audit = audit;
        this.plugin = plugin;
        this.database = database;
        this.boxes = boxes;
        this.sessions = sessions;
        this.menu = menu;
    }

    public void enable() {
        Objects.requireNonNull(plugin.getCommand("shkstorage"), "plugin.yml에 없는 명령: shkstorage").setExecutor(this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission(ADMIN)) {
            sender.sendMessage("권한이 없습니다.");
            return true;
        }
        if (args.length < 2) {
            return false;
        }
        var action = args[0].toLowerCase();
        var name = args[1];
        var online = plugin.getServer().getPlayerExact(name);
        if (action.equals("open") || action.equals("expand")) {
            var site = args.length == 3 ? StorageSite.parse(args[2]).orElse(null) : null;
            if (site == null) {
                return false;
            }
            if (online == null) {
                sender.sendMessage("접속 중인 플레이어가 아닙니다: " + name);
            } else if (action.equals("open")) {
                sessions.open(online, site, menu::show);
            } else {
                menu.show(online, site);
            }
            return true;
        }
        var cached = online != null ? online : plugin.getServer().getOfflinePlayerIfCached(name);
        if (cached == null) {
            sender.sendMessage("서버에 접속한 적이 없는 플레이어입니다: " + name);
            return true;
        }
        var target = cached.getUniqueId();
        if (action.equals("status") && args.length == 2) {
            return run(sender, () -> status(target, name), null);
        }
        if (action.equals("grant") && args.length >= 4) {
            var site = StorageSite.parse(args[2]).orElse(null);
            int rows = parseRows(args[3]);
            if (site == null || rows == 0) {
                return false;
            }
            var request = audit.request(sender, "storage.grant", args, 4);
            if (request == null) {
                return true;
            }
            return run(sender, () -> grant(request, target, name, site, rows),
                    () -> sessions.resize(target, site, rows));
        }
        return false;
    }

    private interface Job {
        List<String> run() throws SQLException;
    }

    private boolean run(CommandSender sender, Job job, Runnable after) {
        var scheduler = plugin.getServer().getScheduler();
        kr.shkworld.shktown.task.PlayerTasks.background(plugin, () -> {
            List<String> output;
            boolean succeeded = true;
            try {
                output = job.run();
            } catch (SQLException | RuntimeException e) {
                plugin.getLogger().log(Level.SEVERE, "/shkstorage 처리 실패", e);
                output = List.of("처리하지 못했습니다. 서버 로그를 확인하세요.");
                succeeded = false;
            }
            var lines = output;
            boolean apply = succeeded && after != null;
            scheduler.runTask(plugin, () -> {
                if (apply) {
                    after.run();
                }
                lines.forEach(sender::sendMessage);
            });
        });
        return true;
    }

    private List<String> status(UUID target, String name) throws SQLException {
        try (var c = database.getConnection()) {
            var rows = boxes.rows(c, target);
            var lines = new ArrayList<String>();
            lines.add(name + " 창고:");
            for (var site : StorageSite.values()) {
                lines.add(" " + site.displayName() + "(" + site.id() + "): " + rows.getOrDefault(site, 0) * 9 + "칸");
            }
            return lines;
        }
    }

    /** 복구·테스트용 해금: 열 수를 {@code rows}까지 늘린다 (결제 없음, 줄이지 않음). */
    private List<String> grant(kr.shkworld.shktown.service.audit.AdminAudit.Request request, UUID target, String name, StorageSite site, int rows)
            throws SQLException {
        int added = JdbcTransaction.run(database, c -> {
            int before = boxes.find(c, target, site).map(StorageBoxStorage.Box::rows).orElse(0);
            int current = before;
            int count = 0;
            for (; current < rows; current++, count++) {
                if (!boxes.addRow(c, target, site, current)) {
                    throw new SQLException("창고 열 수가 동시에 바뀌었습니다.");
                }
            }
            if (count > 0) {
                audit.record(c, request.done(target, name, site.id() + " 창고 해금", before + "열", rows + "열"));
            }
            return count;
        });
        return List.of(added == 0 ? "이미 " + rows + "열 이상입니다. 바꾸지 않았습니다."
                : name + "의 " + site.displayName() + " 창고를 " + rows + "열로 늘렸습니다.");
    }

    private static int parseRows(String text) {
        try {
            int rows = Integer.parseInt(text);
            return rows >= 1 && rows <= StoragePrices.MAX_ROWS ? rows : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
