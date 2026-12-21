package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.audit.AdminAudit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 설정 다시 읽기 창구 (shktown.admin): {@code /shktown reload <이름|all> <사유...>}. 서버를 끄지 않고 yml을 반영한다.
 *
 * <p>각 설정은 원래 있던 다시 읽기 명령(/shktime·/shktransit·/shknav·/shknotice reload)을 그대로 부른다: 권한·사유 기록·실패 때
 * 이전 값 유지는 그 명령의 규칙을 따른다. 문구(messages.yml)는 여기서 직접 읽고, 하나라도 잘못되면 아무것도 바꾸지 않는다.
 * 나머지 설정은 시작할 때 서비스 객체에 넣어 두므로 다시 읽을 수 없다 ({@link #RESTART}).
 */
public final class ReloadCommand implements TabExecutor {
    /** 이름 → 기존 다시 읽기 명령. 순서는 all 이 읽는 순서 (위치 레지스트리를 쓰는 교통·내비는 그 안에서 locations.yml도 다시 읽는다). */
    private static final Map<String, String> DELEGATES = new java.util.LinkedHashMap<>();
    static {
        DELEGATES.put("time", "shktime reload");
        DELEGATES.put("transit", "shktransit reload");
        DELEGATES.put("nav", "shknav reload");
        DELEGATES.put("notice", "shknotice reload");
    }
    static final String MESSAGES = "messages";
    /** 다시 읽기로 반영되지 않는 설정 (서버 재시작 필요). DEPLOY_CHECKLIST에 같은 요약이 있다. */
    static final String RESTART = "config.yml(경제·DB 연결·통화·알바·근접 공격 등), 생활 5종(woodcutting·mining·fishing·farming·skinning), "
            + "health·vitals·healing, 전문 직업·작업대(woodworking·smelting·crafting·recycling·theft·cooking·appraisal·workbench), "
            + "상점·전당포·수리(pawnshop·repair), 공무직·의료(civil-service·medical), 명령·이벤트 등록, 스케줄 주기";

    private final JavaPlugin plugin;
    private final Messages messages;
    private final AdminAudit audit;

    public ReloadCommand(JavaPlugin plugin, Messages messages, AdminAudit audit) {
        this.plugin = plugin;
        this.messages = messages;
        this.audit = audit;
    }

    public void enable() {
        var command = Objects.requireNonNull(plugin.getCommand("shktown"), "plugin.yml에 없는 명령: shktown");
        command.setExecutor(this);
        command.setTabCompleter(this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length < 2 || !args[0].equalsIgnoreCase("reload") || !names().contains(args[1].toLowerCase(Locale.ROOT))) {
            sender.sendMessage("/shktown reload <" + String.join("|", names()) + "> <사유...>");
            sender.sendMessage("재시작 필요: " + RESTART);
            return true;
        }
        var name = args[1].toLowerCase(Locale.ROOT);
        var reason = String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length));
        if (name.equals("all") || name.equals(MESSAGES)) {
            var request = audit.request(sender, "shktown.reload", args, 2);
            if (request == null) {
                return true; // 사유 안내는 audit이 보냈다
            }
            reloadMessages(sender, request);
        }
        for (var entry : DELEGATES.entrySet()) {
            if (name.equals("all") || name.equals(entry.getKey())) {
                plugin.getServer().dispatchCommand(sender, entry.getValue() + " " + reason);
            }
        }
        if (name.equals("all")) {
            sender.sendMessage("재시작 필요(다시 읽지 않음): " + RESTART);
        }
        return true;
    }

    private void reloadMessages(CommandSender sender, AdminAudit.Request request) {
        try {
            messages.reload(plugin);
            audit.recordAsync(request.done(null, Messages.FILE, "문구 다시 읽기", null, null));
            sender.sendMessage(Messages.FILE + "을 다시 읽었습니다.");
        } catch (Exception error) {
            plugin.getLogger().warning(Messages.FILE + "을 다시 읽지 못해 이전 문구를 그대로 씁니다: " + error.getMessage());
            sender.sendMessage(Messages.FILE + "을 읽지 못했습니다. 이전 문구를 그대로 씁니다: " + error.getMessage());
        }
    }

    private static List<String> names() {
        var names = new java.util.ArrayList<String>();
        names.add(MESSAGES);
        names.addAll(DELEGATES.keySet());
        names.add("all");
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
