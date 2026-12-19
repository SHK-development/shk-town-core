package kr.shkworld.shktown.service.audit;

import kr.shkworld.shktown.core.audit.AdminAction;
import kr.shkworld.shktown.core.audit.AdminAction.Actor;
import kr.shkworld.shktown.core.audit.AdminAction.ActorType;
import kr.shkworld.shktown.core.audit.AdminReason;
import kr.shkworld.shktown.core.audit.AdminReasons;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.audit.AdminActionStorage;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

/**
 * 관리 행위의 사유 확인과 기록 (POL-101, operations.md 8.2). 관리 명령과 GM 화면이 같이 쓴다.
 *
 * <p>사용 순서: 명령을 받으면 {@link #request}로 사유를 확인한다(없으면 안내하고 null). 변경이 끝나면
 * {@link Request#done}으로 기록을 만들어, DB를 바꾸는 행위는 그 트랜잭션 안에서 {@link #record}를,
 * 설정 파일·서버 상태처럼 DB 밖을 바꾸는 행위는 바꾼 뒤 {@link #recordAsync}를 부른다.
 */
public final class AdminAudit {
    private final JavaPlugin plugin;
    private final AdminActionStorage storage;
    /** DB 연결 전(점검·안전 종료는 DB보다 먼저 켜진다)에는 null: 서버 로그에만 남긴다. */
    private volatile DataSource database;
    private final AdminReasons reasons;
    private final Messages messages;
    /**
     * GM 화면이 관리 명령을 부르는 동안 표시해 둔 GM ({@link #asGui}). 그 GM의 사유 확인 한 번이 경로 gui가 된다.
     * 서버는 명령 안에서 부른 명령을 바깥 명령이 끝난 뒤 실행하므로(호출 스택이 이어지지 않는다) 실행자로 표시한다.
     * 메인 스레드에서만 읽고 쓴다.
     */
    private final Set<UUID> guiMarks = new HashSet<>();

    public AdminAudit(JavaPlugin plugin, AdminActionStorage storage, AdminReasons reasons, Messages messages) {
        this.plugin = plugin;
        this.storage = storage;
        this.reasons = reasons;
        this.messages = messages;
    }

    /** config.yml {@code admin-audit.reasons}(그룹 → 사유 목록)를 읽는다. DB는 {@link #connect}로 나중에 붙인다. */
    public static AdminAudit load(JavaPlugin plugin, Messages messages) {
        return new AdminAudit(plugin, new AdminActionStorage(), new AdminReasons(reasons(plugin.getConfig())), messages);
    }

    /**
     * {@code admin-audit.reasons}의 그룹 → 사유 목록. 이미 만들어진 서버 config.yml에는 이 구간이 없는데, 그때 Bukkit은 JAR
     * 기본값이 아니라 빈 구간을 준다(DEPLOY_CHECKLIST S12.5와 같은 함정). 그래서 파일에 구간이 없으면 JAR 기본 사유를 쓴다.
     */
    static java.util.Map<String, List<String>> reasons(org.bukkit.configuration.Configuration config) {
        var source = config.isSet("admin-audit.reasons") || config.getDefaults() == null ? config : config.getDefaults();
        var byGroup = new java.util.HashMap<String, List<String>>();
        var section = source.getConfigurationSection("admin-audit.reasons");
        if (section != null) {
            for (var group : section.getKeys(false)) {
                byGroup.put(group, section.getStringList(group));
            }
        }
        return byGroup;
    }

    /** 표를 만들고 DB를 붙인다. 이때부터 {@link #recordAsync}가 DB에도 남긴다. */
    public void connect(DataSource source) throws java.io.IOException, SQLException {
        storage.initialize(source);
        database = source;
    }

    /** 실행자·행위·사유. 대상과 전후 값은 변경을 마친 뒤 {@link #done}으로 채운다. */
    public record Request(Actor actor, String source, String action, String reason) {
        public AdminAction done(UUID targetId, String target, String detail, String before, String after) {
            return new AdminAction(actor, source, action, targetId, target, detail, before, after, reason,
                    System.currentTimeMillis());
        }
    }

    public AdminReasons reasons() {
        return reasons;
    }

    /**
     * 명령의 {@code args[from]}부터를 사유로 읽는다. 사유가 없거나 너무 길면 대표 사유를 안내하고 null.
     */
    public Request request(CommandSender sender, String action, String[] args, int from) {
        boolean gui = sender instanceof Player player && guiMarks.remove(player.getUniqueId());
        return request(sender, gui ? AdminAction.GUI : AdminAction.COMMAND, action, AdminReason.join(args, from));
    }

    /**
     * GM 화면(T-CORE-037)이 GM 본인으로 관리 명령을 부를 때 감싼다. 그 안에서 그 GM의 명령이 확인한 사유 한 번이 경로
     * {@code gui}로 기록된다. 권한 확인과 기록은 직접 입력한 명령과 같다. 끝나면(예외여도) 표시를 지운다: 명령이 사유를 확인하지
     * 않고 끝났어도(사용법 안내 등) 다음 명령에 남지 않는다.
     *
     * <p>명령 실행 중에 부르면 서버가 안의 명령을 바깥 명령이 끝난 뒤로 미뤄 표시가 먼저 지워진다. 스케줄러 작업처럼 명령 밖에서
     * 불러야 한다 ({@link kr.shkworld.shktown.service.gm.GmActions}는 다음 틱에 부른다).
     */
    public boolean asGui(UUID gm, java.util.function.BooleanSupplier call) {
        guiMarks.add(gm);
        try {
            return call.getAsBoolean();
        } finally {
            guiMarks.remove(gm);
        }
    }

    public Request request(CommandSender sender, String source, String action, String reason) {
        var problem = AdminReason.problem(reason);
        if (problem == AdminReason.Problem.MISSING) {
            var examples = String.join(", ", reasons.forAction(action).stream().limit(4).toList());
            sender.sendMessage(messages.get("admin-audit.reason-required", "examples",
                    examples.isEmpty() ? "-" : examples));
            return null;
        }
        if (problem == AdminReason.Problem.TOO_LONG) {
            sender.sendMessage(messages.get("admin-audit.reason-too-long", "max", AdminReason.MAX_LENGTH));
            return null;
        }
        return new Request(actor(sender), source, action, AdminReason.normalize(reason));
    }

    /** 사유 자리의 탭 완성. */
    public List<String> completeReason(String action, String[] args, int from) {
        return reasons.complete(action, args, from);
    }

    public static Actor actor(CommandSender sender) {
        if (sender instanceof Player player) {
            return new Actor(ActorType.PLAYER, player.getUniqueId(), player.getName());
        }
        if (sender instanceof ConsoleCommandSender) {
            return Actor.console();
        }
        return new Actor(ActorType.OTHER, null, sender.getName());
    }

    /**
     * 호출자가 연 트랜잭션({@link JdbcTransaction#run}) 안에서 기록한다. 실패하면 예외가 나서 그 트랜잭션의 변경도
     * 되돌아간다. 서버 로그는 커밋된 뒤에 남긴다: 롤백된 행위가 로그에만 남지 않는다.
     */
    public void record(Connection c, AdminAction action) throws SQLException {
        storage.record(c, action);
        JdbcTransaction.afterCommit(c, () -> log(action));
    }

    /**
     * DB 밖을 바꾼 행위를 별도 트랜잭션으로 기록한다. 서버 로그에는 바로 남기고, DB 기록이 실패하면 SEVERE로 남긴다.
     */
    public void recordAsync(AdminAction action) {
        log(action);
        var source = database;
        if (source == null) {
            plugin.getLogger().severe("DB 연결 전이라 관리 행위를 서버 로그에만 남깁니다: " + line(action));
            return;
        }
        PlayerTasks.background(plugin, () -> {
            try {
                JdbcTransaction.run(source, c -> storage.record(c, action));
            } catch (SQLException | RuntimeException e) {
                plugin.getLogger().log(Level.SEVERE, "관리 행위 DB 기록 실패 (서버 로그에만 남음): " + line(action), e);
            }
        });
    }

    private void log(AdminAction action) {
        plugin.getLogger().info(line(action));
    }

    static String line(AdminAction a) {
        var out = new StringBuilder("[관리기록] ").append(a.actor().name()).append(' ').append(a.action());
        if (a.target() != null) {
            out.append(" 대상=").append(a.target());
        } else if (a.targetId() != null) {
            out.append(" 대상=").append(a.targetId());
        }
        out.append(' ').append(a.detail());
        if (a.before() != null || a.after() != null) {
            out.append(" (").append(a.before()).append(" → ").append(a.after()).append(')');
        }
        return out.append(" 사유=").append(a.reason()).append(" [").append(a.source()).append(']').toString();
    }
}
