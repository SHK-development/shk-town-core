package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.config.location.Locations;
import kr.shkworld.shktown.config.reload.LiveConfigs;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.audit.AdminAudit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 설정 다시 읽기의 한 창구: {@code /shktown reload <이름|all> <사유...>}. 권한은 plugin.yml(shktown.admin).
 *
 * <p>대부분의 설정은 {@link LiveConfigs}에 등록된 기능이 새 값을 검증한 뒤 바꾼다. 잘못된 파일은 이전 값을 그대로 쓴다. 자기 reload
 * 명령이 있는 설정(time·transit·nav·notice)은 그 명령을 그대로 부르므로 기존 명령도 계속 쓸 수 있다. 재시작이 필요한 항목은 실제로
 * 바뀐 것만 알린다.
 */
public final class ReloadCommand implements CommandExecutor, TabCompleter {
    /** 자기 reload 명령이 있는 설정. */
    private static final Map<String, String> DELEGATES = new LinkedHashMap<>();

    static {
        DELEGATES.put("time", "shktime reload");
        DELEGATES.put("transit", "shktransit reload");
        DELEGATES.put("nav", "shknav reload");
        DELEGATES.put("notice", "shknotice reload");
    }

    private static final String MESSAGES = "messages";
    private static final String LOCATIONS = "locations";
    private static final String ALL = "all";
    /** 위치 레지스트리를 쓰는 {@link #DELEGATES}. */
    private static final List<String> LOCATED_DELEGATES = List.of("transit", "nav");

    private final JavaPlugin plugin;
    private final Messages messages;
    private final AdminAudit audit;
    private final LiveConfigs configs;
    private final Locations locations;

    public ReloadCommand(JavaPlugin plugin, Messages messages, AdminAudit audit, LiveConfigs configs, Locations locations) {
        this.plugin = plugin;
        this.messages = messages;
        this.audit = audit;
        this.configs = configs;
        this.locations = locations;
    }

    public void enable() {
        var command = Objects.requireNonNull(plugin.getCommand("shktown"), "plugin.yml에 없는 명령: shktown");
        command.setExecutor(this);
        command.setTabCompleter(this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length < 2 || !args[0].equalsIgnoreCase("reload") || !names().contains(args[1].toLowerCase(Locale.ROOT))) {
            sender.sendMessage("/shktown reload <이름> <사유...>");
            sender.sendMessage("이름: " + String.join(", ", names()));
            return true;
        }
        var name = args[1].toLowerCase(Locale.ROOT);
        if (DELEGATES.containsKey(name)) {
            delegate(sender, name, args);
            return true;
        }
        var request = audit.request(sender, "shktown.reload", args, 2);
        if (request == null) {
            return true; // 사유 안내는 audit이 보냈다
        }
        switch (name) {
            case ALL -> {
                reloadMessages(sender, request);
                // 배율·위치를 먼저 바꿔야 그 값을 쓰는 설정이 새 값으로 풀린다
                delegate(sender, "time", args);
                reloadLocations(sender, request);
                configs.names().forEach(each -> reload(sender, request, each));
                DELEGATES.keySet().stream().filter(each -> !each.equals("time")).forEach(each -> delegate(sender, each, args));
            }
            case MESSAGES -> reloadMessages(sender, request);
            case LOCATIONS -> {
                if (reloadLocations(sender, request)) {
                    configs.locatedNames().forEach(each -> reload(sender, request, each));
                    LOCATED_DELEGATES.forEach(each -> delegate(sender, each, args));
                }
            }
            default -> reload(sender, request, name);
        }
        return true;
    }

    private void delegate(CommandSender sender, String name, String[] args) {
        plugin.getServer().dispatchCommand(sender,
                DELEGATES.get(name) + " " + String.join(" ", Arrays.copyOfRange(args, 2, args.length)));
    }

    private void reload(CommandSender sender, AdminAudit.Request request, String name) {
        var file = name + ".yml";
        var result = configs.reload(name);
        if (!result.applied()) {
            plugin.getLogger().warning(file + "을 다시 읽지 못해 이전 설정을 그대로 씁니다: " + result.error());
            sender.sendMessage("[실패] " + file + ": 이전 설정을 그대로 씁니다. " + result.error());
            return;
        }
        audit.recordAsync(request.done(null, file, "설정 다시 읽기", null, null));
        sender.sendMessage("[적용] " + file);
        if (!result.restart().isEmpty()) {
            sender.sendMessage("  재시작해야 반영되는 변경: " + String.join(", ", result.restart()));
        }
    }

    private boolean reloadLocations(CommandSender sender, AdminAudit.Request request) {
        if (!locations.reload()) {
            sender.sendMessage("[실패] locations.yml: 이전 위치를 그대로 씁니다. 이유는 콘솔에 있습니다.");
            return false;
        }
        audit.recordAsync(request.done(null, "locations.yml", "설정 다시 읽기", null, null));
        int warnings = locations.registry().warnings().size();
        sender.sendMessage("[적용] locations.yml" + (warnings == 0 ? "" : " (경고 " + warnings + "개, 콘솔 확인)"));
        locations.checkNpcs();
        return true;
    }

    private void reloadMessages(CommandSender sender, AdminAudit.Request request) {
        try {
            messages.reload(plugin);
            audit.recordAsync(request.done(null, Messages.FILE, "문구 다시 읽기", null, null));
            sender.sendMessage("[적용] " + Messages.FILE);
        } catch (Exception error) {
            plugin.getLogger().warning(Messages.FILE + "을 다시 읽지 못해 이전 문구를 그대로 씁니다: " + error.getMessage());
            sender.sendMessage("[실패] " + Messages.FILE + ": 이전 문구를 그대로 씁니다. " + error.getMessage());
        }
    }

    private List<String> names() {
        var names = new ArrayList<String>();
        names.add(ALL);
        names.add(MESSAGES);
        names.add(LOCATIONS);
        names.addAll(DELEGATES.keySet());
        names.addAll(configs.names());
        return names;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 1) {
            return "reload".startsWith(args[0].toLowerCase(Locale.ROOT)) ? List.of("reload") : List.of();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("reload")) {
            var prefix = args[1].toLowerCase(Locale.ROOT);
            return names().stream().filter(name -> name.startsWith(prefix)).toList();
        }
        return List.of();
    }
}
