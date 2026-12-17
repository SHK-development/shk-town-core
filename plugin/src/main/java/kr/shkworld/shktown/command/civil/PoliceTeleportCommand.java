package kr.shkworld.shktown.command.civil;

import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.civil.PoliceTeleportMessages;
import kr.shkworld.shktown.service.civil.PoliceTeleportService;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * {@code /경찰이동 <목적지 ID>} (CIVIL-REQ-026). 출근 경찰만, 본부·경찰서에서만 쓴다. 확인 화면이 없다: 이 명령이 곧 이동이며
 * 메뉴 단추가 같은 명령을 실행한다. 탭 완성은 지금 설정·locations.yml에서 풀린 목적지 ID다.
 */
public final class PoliceTeleportCommand implements TabExecutor {
    public static final String NAME = "경찰이동";

    private final JavaPlugin plugin;
    private final PoliceTeleportService service;
    private final Messages messages;

    public PoliceTeleportCommand(JavaPlugin plugin, PoliceTeleportService service, Messages messages) {
        this.plugin = plugin;
        this.service = service;
        this.messages = messages;
    }

    public void enable() {
        var command = Objects.requireNonNull(plugin.getCommand(NAME), "plugin.yml에 " + NAME + " 명령이 없습니다");
        command.setExecutor(this);
        command.setTabCompleter(this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(messages.get("police-tp.players-only"));
            return true;
        }
        if (args.length != 1) {
            player.sendMessage(messages.get("police-tp.usage"));
            return true;
        }
        service.go(player, args[0], outcome -> {
            if (player.isOnline()) {
                player.sendMessage(PoliceTeleportMessages.of(messages, outcome));
            }
        });
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || args.length != 1 || !service.onDutyPolice(player)) {
            return List.of();
        }
        var typed = args[0].toLowerCase(Locale.ROOT);
        return service.places().places().stream().map(place -> place.id()).filter(id -> id.startsWith(typed)).toList();
    }
}
