package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.config.reload.LiveConfigs;
import kr.shkworld.shktown.core.license.LicenseCategory;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.listener.living.LicenseGradeChangedEvent;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.license.PlayerLicenseRepository;
import kr.shkworld.shktown.service.audit.AdminAudit;
import kr.shkworld.shktown.task.PlayerTasks;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.Configuration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.sql.DataSource;

/**
 * {@code /shkdev preset ...} (개발 서버 테스트 계정 프리셋). {@link DevCommands}가 명령이 켜져 있고 shktown.dev 권한이 있는
 * 플레이어일 때만 넘겨 준다. 프리셋 이름은 설정({@link DevPresets})에서 오고, {@code list}와 {@code reset}은 예약된 하위 명령이다.
 *
 * <p>{@code reset}은 대상의 라이센스(생활·전문·장착)·직업 등급·공무직 소속을 지우고 잔액을 0으로 만든다. 가방과 보관함은
 * 건드리지 않는다. 순서: 공무직 해임(기존 명령) → 라이센스·직업 기록 삭제(DB, 한 트랜잭션) → 잔액 0(경제 서비스).
 */
public final class DevPresetCommands {
    static final String ACTION = "dev.preset";
    static final String RESET_ACTION = "dev.preset-reset";
    /** 공무직 해임은 기존 관리 명령을 쓴다 (소속·직급 정리, 기록 포함). {@link DevPresets}의 자리표시 틀이다. */
    static final String DISMISS = "shkcivil 해임 {target} {reason}";
    private static final PlayerLicenseRepository LICENSES = new PlayerLicenseRepository();
    private static final List<String> RESERVED = List.of("list", "reset");

    private final JavaPlugin plugin;
    private final boolean enabled;
    private volatile DevPresets presets;
    private final DevPresetService service;
    private final AdminAudit audit;
    private final Messages messages;
    private final Supplier<DataSource> database;
    private final Supplier<List<String>> players;
    /** 이름으로 접속 중인 플레이어 (정확히 일치, 없으면 null). */
    private final Function<String, Player> online;
    private final DevCommands dev;

    /** 서버에 붙이는 조립: 설정에서 프리셋·옵션을 읽고, 단계는 스케줄러(메인 스레드)에서 실행한다. */
    public static DevPresetCommands create(JavaPlugin plugin, boolean enabled, DevCommands dev, AdminAudit audit,
                                    Messages messages, Supplier<DataSource> database) {
        var host = new DevPresetRunner.Host() {
            @Override
            public void later(Runnable task, long ticks) {
                plugin.getServer().getScheduler().runTaskLater(plugin, task, ticks);
            }

            @Override
            public int pending() {
                return PlayerTasks.pendingAll(plugin);
            }
        };
        var service = new DevPresetService(plugin.getServer(), host, DevPresets.Options.load(plugin.getConfig()),
                messages, audit::recordAsync);
        return new DevPresetCommands(plugin, enabled, DevPresets.load(plugin.getConfig(), plugin.getLogger()::warning), service,
                audit, messages, database, () -> plugin.getServer().getOnlinePlayers().stream()
                        .map(Player::getName).toList(), plugin.getServer()::getPlayerExact, dev);
    }

    DevPresetCommands(JavaPlugin plugin, boolean enabled, DevPresets presets, DevPresetService service,
                      AdminAudit audit, Messages messages, Supplier<DataSource> database, Supplier<List<String>> players,
                      Function<String, Player> online, DevCommands dev) {
        this.plugin = plugin;
        this.enabled = enabled;
        this.presets = presets;
        this.service = service;
        this.audit = audit;
        this.messages = messages;
        this.database = database;
        this.players = players;
        this.online = online;
        this.dev = dev;
    }

    /** 다시 읽기 준비 (config.yml {@code dev-commands.presets}·{@code preset-options}). 새로 틀린 프리셋이 있으면 거절한다. */
    public LiveConfigs.Change prepareReload(Configuration config) {
        var known = new ArrayList<String>();
        DevPresets.load(plugin.getConfig(), known::add);
        var warnings = new ArrayList<String>();
        var next = DevPresets.load(config, warnings::add);
        LiveConfigs.rejectNew("개발용 프리셋", known, warnings);
        var options = DevPresets.Options.load(config);
        return LiveConfigs.Change.of(() -> {
            presets = next;
            service.reload(options);
        });
    }

    /** 탭 완성 후보: 이름·예약어(2번째 인자), 대상 이름(3번째). 사유는 호출한 쪽이 붙인다. */
    List<String> candidates(String[] args) {
        if (args.length == 2) {
            var out = new ArrayList<>(presets.names());
            out.addAll(RESERVED);
            return out;
        }
        return args.length == 3 && !args[1].equals("list") ? players.get() : List.of();
    }

    void run(Player executor, String[] args) {
        // args[0] == "preset"
        if (args.length < 2) {
            messages.send(executor, "dev-preset.usage");
            return;
        }
        switch (args[1]) {
            case "list" -> list(executor);
            case "reset" -> reset(executor, args);
            default -> apply(executor, args);
        }
    }

    private void list(CommandSender executor) {
        var names = presets.names();
        if (names.isEmpty()) {
            messages.send(executor, "dev-preset.list-empty");
            return;
        }
        messages.send(executor, "dev-preset.list-header", "count", names.size());
        for (var name : names) {
            messages.send(executor, "dev-preset.list-entry", "name", name, "count",
                    presets.lines(name).orElseThrow().size());
        }
    }

    private void apply(Player executor, String[] args) {
        var lines = presets.lines(args[1]);
        if (lines.isEmpty()) {
            messages.send(executor, "dev-preset.unknown", "name", args[1]);
            return;
        }
        if (args.length < 4) {
            messages.send(executor, "dev-preset.usage");
            return;
        }
        var target = target(executor, args[2]);
        var request = target == null ? null : audit.request(executor, ACTION, args, 3);
        if (request == null) {
            return;
        }
        var id = target.getUniqueId();
        var steps = lines.get().stream().map(template -> service.consoleStep(
                DevPresets.render(template, target.getName(), id, request.reason()),
                DevPresets.selfAudited(template))).toList();
        if (!service.start(executor, id, target.getName(), "preset", "프리셋 " + args[1], steps, request)) {
            messages.send(executor, "dev-preset.busy", "player", target.getName());
        }
    }

    /** dev-commands.enabled가 꺼져 있으면 하지 않는다 (운영 서버에서 계정 초기화 금지). */
    void reset(Player executor, String[] args) {
        if (!enabled) {
            executor.sendMessage("개발용 테스트 명령이 꺼져 있습니다. (config.yml dev-commands.enabled)");
            return;
        }
        if (args.length < 4) {
            messages.send(executor, "dev-preset.usage");
            return;
        }
        var target = target(executor, args[2]);
        var request = target == null ? null : audit.request(executor, RESET_ACTION, args, 3);
        if (request == null) {
            return;
        }
        var source = database.get();
        if (source == null) {
            messages.send(executor, "dev-preset.no-database");
            return;
        }
        var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
        if (registration == null) {
            messages.send(executor, "dev-preset.no-economy");
            return;
        }
        var id = target.getUniqueId();
        var name = target.getName();
        var steps = List.of(
                service.consoleStep(DevPresets.render(DISMISS, name, id, request.reason()),
                        DevPresets.selfAudited(DISMISS)),
                deleteRecords(source, request, id, name),
                zeroMoney(target, registration.getProvider(), request));
        if (!service.start(executor, id, name, "reset", "계정 초기화", steps, request)) {
            messages.send(executor, "dev-preset.busy", "player", name);
        }
    }

    private Player target(CommandSender executor, String name) {
        var target = online.apply(name);
        if (target == null) {
            messages.send(executor, "dev-preset.offline", "player", name);
        }
        return target;
    }

    /** 라이센스·직업·장착 기록을 한 트랜잭션으로 지우고 같은 트랜잭션에서 기록한다 (실패하면 둘 다 되돌아감). */
    private DevPresetRunner.Step deleteRecords(DataSource source, AdminAudit.Request request,
                                               java.util.UUID id, String name) {
        return new DevPresetRunner.Step("라이센스·직업 기록 삭제 (DB)", true, context ->
                PlayerTasks.background(plugin, () -> {
                    try {
                        var removed = JdbcTransaction.run(source, connection -> {
                            var result = LICENSES.deleteAll(connection, id);
                            audit.record(connection, request.done(id, name, "계정 초기화: 라이센스·직업 기록 삭제",
                                    "생활 " + result.life() + "·전문 " + result.professional() + "·장착 "
                                            + result.equipped() + "·보유 " + result.owned(), "없음"));
                            return result;
                        });
                        context.out("삭제: 생활 " + removed.life() + ", 전문 " + removed.professional() + ", 장착 "
                                + removed.equipped() + ", 보유 " + removed.owned());
                        refreshGrades(id);
                    } catch (SQLException | RuntimeException error) {
                        context.fail("DB 오류: " + error.getMessage());
                    }
                }));
    }

    /** 지워진 등급을 캐시하는 생활 직업(낚시·농사 등)이 다시 읽도록 알린다 (재접속 전까지 옛 등급이 남지 않게). */
    private void refreshGrades(java.util.UUID id) {
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            for (var type : LicenseType.values()) {
                if (type.getCategory() == LicenseCategory.LIFE) {
                    plugin.getServer().getPluginManager().callEvent(new LicenseGradeChangedEvent(id, type, false, false));
                }
            }
        });
    }

    private DevPresetRunner.Step zeroMoney(Player target, Economy economy, AdminAudit.Request request) {
        return new DevPresetRunner.Step("잔액 0", true, context -> {
            if (!dev.applyMoney(target, economy, request, "set", 0)) {
                context.fail("잔액을 바꾸지 못했습니다");
            }
        });
    }
}
