package kr.shkworld.shktown.service.notice;

import kr.shkworld.shktown.core.notice.Notice;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.SqlSchema;
import kr.shkworld.shktown.service.phone.PhoneText;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.io.File;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 폰 공지 앱 (기획 없음, 단순 임시안, PM 지시 2026-12-17). 운영진이 {@code plugins/SHKTown/notices.yml}로 관리하고
 * 플레이어별 읽음만 DB({@code notice_reads})에 남긴다.
 *
 * <p>명령: {@code /공지}(목록, 위가 최신), {@code /공지 <번호>}(읽기, 읽음 처리), 운영 {@code /shknotice reload}.
 * 값: {@code %shktown_notice_unread%}(= {@code badge_notice}), {@code %shktown_notice_count%},
 * {@code %shktown_notice_<n>_id|title|date|body|read%}, 폰 화면 줄 {@code %shktown_notice_<n>_body_<1~6>%}.
 */
public final class Notices implements Listener {
    static final String ADMIN_PERMISSION = "shktown.notice.admin";
    private static final int LIST_LIMIT = 10;
    /** 폰 공지 화면의 본문 줄 수. */
    static final int BODY_LINES = 6;

    private final JavaPlugin plugin;
    private final DataSource database;
    private final PlayerTasks tasks;
    private final Messages messages;
    private final File file;
    private final kr.shkworld.shktown.service.audit.AdminAudit audit;
    private volatile List<Notice> notices = List.of();
    /** 접속자 → 읽은 공지 ID. 읽기 전이면 없음. */
    private final Map<UUID, Set<String>> reads = new ConcurrentHashMap<>();

    public Notices(JavaPlugin plugin, DataSource database, PlayerTasks tasks, Messages messages, kr.shkworld.shktown.service.audit.AdminAudit audit) {
        this.audit = audit;
        this.plugin = plugin;
        this.database = database;
        this.tasks = tasks;
        this.messages = messages;
        this.file = new File(plugin.getDataFolder(), "notices.yml");
    }

    public void enable() throws IOException, SQLException {
        SqlSchema.run(database, List.of("/db/notice_reads.sql"));
        if (!file.exists()) {
            plugin.saveResource("notices.yml", false);
        }
        reload(plugin.getServer().getConsoleSender());
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getOnlinePlayers().forEach(player -> load(player, false));
        Objects.requireNonNull(plugin.getCommand("공지"), "plugin.yml에 없는 명령: 공지")
                .setExecutor((sender, command, label, args) -> {
                    command(sender, args);
                    return true;
                });
        Objects.requireNonNull(plugin.getCommand("shknotice"), "plugin.yml에 없는 명령: shknotice")
                .setExecutor((sender, command, label, args) -> {
                    if (!sender.hasPermission(ADMIN_PERMISSION)) {
                        messages.send(sender, "common.no-permission");
                    } else if (args.length >= 1 && args[0].equalsIgnoreCase("reload")) {
                        var request = audit.request(sender, "notice.reload", args, 1);
                        if (request != null) {
                            int before = notices.size();
                            reload(sender);
                            audit.recordAsync(request.done(null, "notices.yml", "공지 파일 다시 읽기",
                                    before + "개", notices.size() + "개"));
                        }
                    } else {
                        sender.sendMessage("/shknotice reload <사유...>");
                    }
                    return true;
                });
    }

    private void reload(CommandSender sender) {
        var loaded = Notice.parse(YamlConfiguration.loadConfiguration(file).getMapList("notices"));
        loaded.warnings().forEach(warning -> plugin.getLogger().warning("notices.yml " + warning));
        notices = loaded.notices();
        var summary = "공지 " + loaded.notices().size() + "개를 읽었습니다 (경고 " + loaded.warnings().size() + "개).";
        plugin.getLogger().info(summary);
        if (sender instanceof Player) {
            sender.sendMessage(summary);
        }
    }

    // ---------------------------------------------------------------- 명령

    private void command(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "common.player-only");
            return;
        }
        var current = notices;
        if (args.length == 0) {
            if (current.isEmpty()) {
                messages.send(player, "notice.empty");
                return;
            }
            var read = reads.getOrDefault(player.getUniqueId(), Set.of());
            messages.tell(player, "notice.header", "unread", unread(current, read));
            for (int i = 0; i < Math.min(LIST_LIMIT, current.size()); i++) {
                var notice = current.get(i);
                messages.tell(player, read.contains(notice.id()) ? "notice.line" : "notice.line-unread",
                        "number", i + 1, "title", notice.title(), "date", notice.date());
            }
            return;
        }
        int index;
        try {
            index = Integer.parseInt(args[0]);
        } catch (NumberFormatException e) {
            index = -1;
        }
        // "조용히": 폰은 본문을 자기 화면에 보여 주므로 읽음 표시만 한다
        boolean quiet = args.length == 2 && args[1].equals("조용히");
        if (args.length != 1 && !quiet || index < 1 || index > current.size()) {
            messages.send(player, "notice.usage", "count", current.size());
            return;
        }
        var notice = current.get(index - 1);
        if (!quiet) {
            messages.tell(player, "notice.title", "title", notice.title(), "date", notice.date());
        }
        if (!quiet && !notice.body().isEmpty()) {
            messages.tell(player, "notice.body", "body", notice.body());
        }
        markRead(player.getUniqueId(), notice.id());
    }

    private void markRead(UUID player, String noticeId) {
        var read = reads.get(player);
        if (read != null && read.contains(noticeId)) {
            return;
        }
        long now = System.currentTimeMillis();
        tasks.run(player, c -> {
            try (var statement = c.prepareStatement(
                    "INSERT IGNORE INTO notice_reads (player_uuid, notice_id, read_at) VALUES (?, ?, ?)")) {
                statement.setString(1, player.toString());
                statement.setString(2, noticeId);
                statement.setLong(3, now);
                statement.executeUpdate();
            }
            return null;
        }, ignored -> {
            var current = reads.get(player);
            if (current != null) {
                current.add(noticeId);
            }
        }, () -> plugin.getLogger().warning("공지 읽음을 저장하지 못했습니다: " + player + " " + noticeId));
    }

    // ---------------------------------------------------------------- 접속

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        load(event.getPlayer(), true);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        reads.remove(event.getPlayer().getUniqueId());
    }

    private void load(Player player, boolean announce) {
        var id = player.getUniqueId();
        tasks.run(player, c -> readIds(c, id), read -> {
            if (!player.isOnline()) {
                return;
            }
            reads.put(id, ConcurrentHashMap.newKeySet());
            reads.get(id).addAll(read);
            int unread = unread(notices, read);
            if (announce && unread > 0) {
                messages.tell(player, "notice.unread-notice", "count", unread);
            }
        }, () -> plugin.getLogger().warning("공지 읽음을 읽지 못했습니다: " + id));
    }

    private static Set<String> readIds(Connection c, UUID player) throws SQLException {
        var result = new HashSet<String>();
        try (var statement = c.prepareStatement("SELECT notice_id FROM notice_reads WHERE player_uuid = ?")) {
            statement.setString(1, player.toString());
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    result.add(rows.getString(1));
                }
            }
        }
        return result;
    }

    private static int unread(List<Notice> notices, Set<String> read) {
        return (int) notices.stream().filter(notice -> !read.contains(notice.id())).count();
    }

    // ---------------------------------------------------------------- 상태 값

    /** params 전체 ({@code notice_...}, {@code badge_notice}). 읽음을 읽기 전이면 안 읽은 수는 빈 값. 모르는 키는 null. */
    public String placeholder(OfflinePlayer player, String params) {
        var current = notices;
        var read = reads.get(player.getUniqueId());
        if (params.equals("badge_notice") || params.equals("notice_unread")) {
            return read == null ? "" : String.valueOf(unread(current, read));
        }
        if (params.equals("notice_count")) {
            return String.valueOf(current.size());
        }
        var parts = params.split("_", 3);
        if (parts.length != 3) {
            return null;
        }
        int index;
        try {
            index = Integer.parseInt(parts[1]);
        } catch (NumberFormatException e) {
            return null;
        }
        if (index < 1) {
            return null;
        }
        int line = bodyLine(parts[2]);
        if (line > 0) {
            return index > current.size() ? "" : PhoneText.line(current.get(index - 1).body(), BODY_LINES, line);
        }
        if (index > current.size()) {
            return List.of("id", "title", "date", "body", "read").contains(parts[2]) ? "" : null;
        }
        var notice = current.get(index - 1);
        return switch (parts[2]) {
            case "id" -> notice.id();
            case "title" -> notice.title();
            case "date" -> notice.date();
            case "body" -> notice.body();
            case "read" -> read == null ? "" : String.valueOf(read.contains(notice.id()));
            default -> null;
        };
    }

    /** {@code body_<줄>}의 줄 번호. 다른 키나 범위 밖이면 0. */
    private static int bodyLine(String field) {
        return field.matches("body_[1-" + BODY_LINES + "]") ? field.charAt(field.length() - 1) - '0' : 0;
    }
}
