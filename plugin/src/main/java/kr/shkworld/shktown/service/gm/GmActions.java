package kr.shkworld.shktown.service.gm;

import io.papermc.paper.event.player.AsyncChatEvent;
import kr.shkworld.shktown.core.audit.AdminAction;
import kr.shkworld.shktown.core.audit.AdminReason;
import kr.shkworld.shktown.core.gm.GmActionSpec;
import kr.shkworld.shktown.core.gm.GmLookups;
import kr.shkworld.shktown.core.gm.GmPendingActions;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.audit.AdminAudit;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * GM 화면의 실행 동작 (T-CORE-037, POL-101 ②, operations.md 8.3). 메뉴 버튼이 {@code /shkgm act <id> [값...]}을 부르면
 * 조회 중인 대상으로 확인 대기를 만들고, 숫자 입력·사유 선택을 거쳐 {@code /shkgm confirm}에서 실행한다.
 *
 * <ul>
 *   <li>실행은 GM 본인으로 기존 명령을 부른다 ({@link Player#performCommand}). 권한 확인은 그 명령이 그대로 한다.</li>
 *   <li>SHK 관리 명령(audit: command)은 사유를 명령 끝에 붙이고 {@link AdminAudit#asGui}로 감싸 경로 gui로 기록된다.</li>
 *   <li>확인한 명령은 다음 틱에 부른다 ({@link #dispatch}).</li>
 *   <li>기성 플러그인 명령(audit: gui)은 Core가 {@code gm.<id>}로 먼저 기록한 뒤 부른다. 그 창 안에서 바뀐 값은 알파에서
 *       추적하지 않는다 (T-CORE-040).</li>
 *   <li>확인 화면을 열기 전에 권한을 먼저 본다: config의 permission, 없으면 명령에 등록된 권한.</li>
 * </ul>
 */
public final class GmActions implements Listener {
    private final JavaPlugin plugin;
    private final GmLookups lookups;
    private final GmPendingActions pending;
    private volatile Map<String, GmActionSpec> specs;
    private final AdminAudit audit;
    private final GmMenus menus;
    private final Messages messages;
    private volatile String cancelWord;
    private final LongSupplier clock;
    private final String permission;
    private final GmNames names;

    /**
     * @param permission GM 화면 권한 (조회를 볼 수 있는 권한)
     * @param names      확인 화면에 보일 버튼 값의 이름
     */
    public GmActions(JavaPlugin plugin, GmLookups lookups, GmPendingActions pending, Map<String, GmActionSpec> specs,
                     AdminAudit audit, GmMenus menus, Messages messages, String cancelWord, LongSupplier clock,
                     String permission, GmNames names) {
        this.permission = permission;
        this.names = names;
        this.plugin = plugin;
        this.lookups = lookups;
        this.pending = pending;
        this.specs = Map.copyOf(specs);
        this.audit = audit;
        this.menus = menus;
        this.messages = messages;
        this.cancelWord = cancelWord;
        this.clock = clock;
    }

    /** 다시 읽기(/shktown reload config). 이미 고른 동작은 그때 내용 그대로 확인·실행된다. */
    public void reload(Map<String, GmActionSpec> specs, String cancelWord) {
        this.specs = Map.copyOf(specs);
        this.cancelWord = cancelWord;
    }

    /** config {@code gm.actions}. 잘못된 항목은 경고를 남기고 뺀다 (나머지 동작은 쓴다). */
    public static Map<String, GmActionSpec> load(ConfigurationSection section, Consumer<String> warn) {
        var out = new LinkedHashMap<String, GmActionSpec>();
        if (section == null) {
            return out;
        }
        for (var id : section.getKeys(false)) {
            var entry = section.getConfigurationSection(id);
            if (entry == null) {
                continue;
            }
            try {
                out.put(id, new GmActionSpec(id, entry.getString("label"), entry.getString("content"),
                        entry.getString("command"),
                        GmActionSpec.Audit.valueOf(entry.getString("audit", "command").toUpperCase(Locale.ROOT)),
                        entry.getString("reasons"), entry.getString("permission"),
                        GmActionSpec.Input.valueOf(entry.getString("input", "none").toUpperCase(Locale.ROOT)),
                        entry.getString("prompt"), entry.getStringList("names")));
            } catch (IllegalArgumentException e) {
                warn.accept("config gm.actions." + id + "을(를) 쓰지 않습니다: " + e.getMessage());
            }
        }
        return out;
    }

    public List<String> ids() {
        return specs.keySet().stream().sorted().toList();
    }

    public Optional<GmPendingActions.Pending> pending(java.util.UUID gm) {
        return pending.current(gm, clock.getAsLong());
    }

    /** 확인 화면·입력 안내에 보일 내용: 버튼 값에 한국어 이름을 붙인다 (명령 줄은 코드 그대로). */
    public String content(GmPendingActions.Pending pending) {
        return pending.action().describe(names.show(pending.action().names(), pending.args()), pending.input());
    }

    /** 확인 화면에 보일 대표 사유 (동작의 사유 그룹, 그다음 공통 사유). */
    public List<String> reasons(GmActionSpec spec) {
        return audit.reasons().forAction(spec.reasons() + "." + spec.id());
    }

    /** {@code /shkgm act <id> [값...]}. */
    public void act(Player gm, String id, List<String> args) {
        var lookup = lookups.viewable(gm.getUniqueId(), gm.hasPermission(permission)).orElse(null);
        if (lookup == null) {
            messages.send(gm, "gm.no-lookup");
            return;
        }
        var spec = specs.get(id);
        if (spec == null) {
            messages.send(gm, "gm.action.unknown", "action", id);
            return;
        }
        if (args.size() != spec.arguments()) {
            messages.send(gm, "gm.action.arguments", "action", spec.label(), "count", spec.arguments());
            return;
        }
        for (var value : args) {
            if (!GmActionSpec.validArgument(value)) {
                messages.send(gm, "gm.action.bad-argument", "value", value);
                return;
            }
        }
        if (!runnable(gm, spec)) {
            return;
        }
        if (spec.audit() == GmActionSpec.Audit.NONE) {
            pending.cancel(gm.getUniqueId()); // 보기만 하는 명령: 확인 없이 바로 부른다 (고르던 다른 동작은 버린다)
            dispatch(gm, spec, spec.render(lookup.targetName(), args, null, null), null);
            return;
        }
        var started = pending.start(gm.getUniqueId(), spec, lookup.target(), lookup.targetName(), args, clock.getAsLong());
        if (started.stage() == GmPendingActions.Stage.INPUT) {
            gm.closeInventory();
            messages.send(gm, "gm.action.input-prompt", "prompt", spec.prompt(), "content", content(started),
                    "cancel", cancelWord);
            return;
        }
        menus.confirm(gm);
    }

    /** {@code /shkgm reason <번호>|type}: 대표 사유를 고르거나 채팅 입력을 시작한다. */
    public void reason(Player gm, String choice) {
        var current = pending(gm.getUniqueId()).orElse(null);
        if (current == null || current.stage() == GmPendingActions.Stage.INPUT) {
            messages.send(gm, "gm.action.no-pending");
            return;
        }
        if (choice.equalsIgnoreCase("type")) {
            pending.typeReason(gm.getUniqueId(), clock.getAsLong());
            gm.closeInventory();
            messages.send(gm, "gm.action.reason-prompt", "cancel", cancelWord);
            return;
        }
        int index;
        try {
            index = Integer.parseInt(choice) - 1;
        } catch (NumberFormatException e) {
            index = -1;
        }
        var list = reasons(current.action());
        if (index < 0 || index >= list.size()) {
            messages.send(gm, "gm.action.reason-unknown", "value", choice);
            return;
        }
        pending.reason(gm.getUniqueId(), list.get(index), clock.getAsLong());
        menus.confirm(gm);
    }

    /**
     * {@code /shkgm confirm}: 확인 대기를 실행한다.
     *
     * @return SHK 관리 명령을 실행했으면 true (대상의 값이 바뀌었을 수 있어 조회를 다시 불러온다)
     */
    public boolean confirm(Player gm) {
        var current = pending(gm.getUniqueId()).orElse(null);
        if (current == null) {
            messages.send(gm, "gm.action.no-pending");
            return false;
        }
        if (current.stage() != GmPendingActions.Stage.READY) {
            messages.send(gm, "gm.action.reason-missing");
            return false;
        }
        var spec = current.action();
        if (!runnable(gm, spec)) {
            pending.cancel(gm.getUniqueId());
            return false;
        }
        var taken = pending.take(gm.getUniqueId(), clock.getAsLong()).orElse(null);
        if (taken == null) {
            messages.send(gm, "gm.action.no-pending"); // 그 사이 다른 클릭이 먼저 실행했거나 시간이 지났다
            return false;
        }
        gm.closeInventory();
        var line = taken.commandLine();
        if (spec.audit() == GmActionSpec.Audit.COMMAND) {
            dispatch(gm, spec, line, null);
            return true;
        }
        // 기성 플러그인은 열린 창 안의 변경을 알려 주지 않으므로, 사유와 부른 명령을 먼저 남기고 부른다 (operations.md 8.3)
        var request = audit.request(gm, AdminAction.GUI, spec.actionKey(), taken.reason());
        if (request == null) {
            return false;
        }
        dispatch(gm, spec, line, request.done(taken.target(), taken.targetName(),
                content(taken) + " 실행: /" + line, null, null));
        return false;
    }

    /**
     * 확인한 명령을 다음 틱에 GM 본인으로 부른다. 지금은 {@code /shkgm confirm}(메뉴 단추가 부른 명령) 안이라, 서버가 새 명령을
     * 바깥 명령이 끝난 뒤로 미루고 실행 결과도 늘 성공으로 돌려준다. 다음 틱(스케줄러 작업)에는 바깥 명령이 없어 그 자리에서
     * 끝까지 실행되고 결과를 받는다 ({@link AdminAudit#asGui}의 표시도 그 안에서만 쓰인다).
     *
     * @param record 기성 플러그인 동작: 부르기 전에 남길 기록. SHK 관리 명령은 null (명령이 스스로 기록하고, GM을 표시해 경로를
     *               gui로). 보기만 하는 동작도 null
     */
    private void dispatch(Player gm, GmActionSpec spec, String line, AdminAction record) {
        var id = gm.getUniqueId();
        var scheduler = plugin.getServer().getScheduler();
        scheduler.runTask(plugin, () -> {
            var online = plugin.getServer().getPlayer(id);
            if (online == null) {
                return; // 그 사이 나갔다: 부르지 않고 기록도 남기지 않는다
            }
            boolean ran;
            if (record != null) {
                audit.recordAsync(record);
                ran = online.performCommand(line);
            } else {
                ran = audit.asGui(id, () -> online.performCommand(line));
            }
            if (!ran) {
                messages.send(online, "gm.action.command-failed", "command", spec.commandName());
            }
        });
    }

    public void cancel(Player gm) {
        if (pending(gm.getUniqueId()).isEmpty()) {
            messages.send(gm, "gm.action.no-pending");
            return;
        }
        pending.cancel(gm.getUniqueId());
        messages.send(gm, "gm.action.cancelled");
    }

    /** 명령이 서버에 있고 GM이 쓸 수 있는가. 아니면 안내하고 false. */
    private boolean runnable(Player gm, GmActionSpec spec) {
        var command = plugin.getServer().getCommandMap().getCommand(spec.commandName());
        if (command == null) {
            messages.send(gm, "gm.action.command-missing", "command", spec.commandName());
            return false;
        }
        boolean allowed = spec.permission().isEmpty() ? command.testPermissionSilent(gm) : gm.hasPermission(spec.permission());
        if (!allowed) {
            messages.send(gm, "gm.action.no-permission", "action", spec.label());
            return false;
        }
        return true;
    }

    /** 숫자·사유를 기다리는 GM의 채팅은 다른 사람에게 보내지 않고 가져온다. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncChatEvent event) {
        var gm = event.getPlayer();
        var current = pending(gm.getUniqueId()).orElse(null);
        if (current == null || !current.awaitsChat()) {
            return;
        }
        event.setCancelled(true);
        var text = PlainTextComponentSerializer.plainText().serialize(event.message()).strip();
        plugin.getServer().getScheduler().runTask(plugin, () -> chat(gm, text));
    }

    void chat(Player gm, String text) {
        if (!gm.isOnline()) {
            return;
        }
        if (text.equals(cancelWord)) {
            cancel(gm);
            return;
        }
        var current = pending(gm.getUniqueId()).orElse(null);
        if (current == null) {
            messages.send(gm, "gm.action.no-pending");
            return;
        }
        long now = clock.getAsLong();
        if (current.stage() == GmPendingActions.Stage.INPUT) {
            if (pending.input(gm.getUniqueId(), text, now) == GmPendingActions.Result.INVALID) {
                messages.send(gm, "gm.action.input-invalid", "value", text, "cancel", cancelWord);
                return;
            }
        } else if (current.typingReason()) {
            if (pending.reason(gm.getUniqueId(), text, now) == GmPendingActions.Result.INVALID) {
                gm.sendMessage(AdminReason.problem(text) == AdminReason.Problem.TOO_LONG
                        ? messages.get("admin-audit.reason-too-long", "max", AdminReason.MAX_LENGTH)
                        : messages.get("gm.action.reason-prompt", "cancel", cancelWord));
                return;
            }
        }
        menus.confirm(gm);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        pending.cancel(event.getPlayer().getUniqueId());
    }

    public void close() {
        pending.clearAll();
    }
}
