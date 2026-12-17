package kr.shkworld.shktown.command;

import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.transit.TransitUse;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * {@code /교통} (별칭 /버스 /기차 /택시, 이름은 [임시]). 정류장·역·택시 승강장 근처에서 쓴다.
 * <ul>
 *   <li>{@code /교통 이용 <목적지 ID>}: 이용한다. 이용 메뉴의 단추가 같은 명령을 실행한다.</li>
 *   <li>{@code /교통}, {@code /교통 열기}: 이용 메뉴를 연다 (메뉴가 없으면 목록).</li>
 *   <li>{@code /교통 목록}: 갈 수 있는 곳을 글로 보여 준다.</li>
 * </ul>
 */
public final class TransitCommand implements TabExecutor {
    public static final String NAME = "교통";
    private static final int LIST_LIMIT = 20;

    private final JavaPlugin plugin;
    private final TransitUse use;
    private final Messages messages;

    public TransitCommand(JavaPlugin plugin, TransitUse use, Messages messages) {
        this.plugin = plugin;
        this.use = use;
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
            sender.sendMessage(messages.get("transit-use.players-only"));
            return true;
        }
        var sub = args.length == 0 ? "열기" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "열기" -> open(player);
            case "목록" -> list(player);
            case "이용" -> {
                if (args.length == 2) {
                    use.use(player, args[1]);
                } else {
                    player.sendMessage(messages.get("transit-use.usage"));
                }
            }
            default -> player.sendMessage(messages.get("transit-use.usage"));
        }
        return true;
    }

    private void open(Player player) {
        if (use.here(player).isEmpty()) {
            player.sendMessage(messages.get("transit-use.not-here"));
            return;
        }
        var menu = use.config().menu();
        var ui = plugin.getServer().getPluginCommand("shkui");
        if (menu.isEmpty() || ui == null || ui.getExecutor() == plugin) { // 연결 전에는 Bukkit이 플러그인을 실행기로 돌려준다
            list(player);
            return;
        }
        plugin.getServer().dispatchCommand(plugin.getServer().getConsoleSender(), "shkui open " + menu + " " + player.getName());
    }

    private void list(Player player) {
        var here = use.here(player);
        if (here.isEmpty()) {
            player.sendMessage(messages.get("transit-use.not-here"));
            return;
        }
        var options = use.options(use.config(), here);
        player.sendMessage(messages.get("transit-use.list-header", "station", here.get().station().name(), "count",
                String.valueOf(options.size())));
        int shown = 0;
        for (var option : options) {
            if (shown++ == LIST_LIMIT) {
                player.sendMessage(messages.get("transit-use.list-more", "count", String.valueOf(options.size() - LIST_LIMIT)));
                break;
            }
            player.sendMessage(option.fare().isPresent()
                    ? messages.get("transit-use.list-line", "id", option.station().id(), "name", option.station().name(),
                            "fare", String.format("%,d", option.fare().getAsLong()))
                    : messages.get("transit-use.list-line-undecided", "id", option.station().id(), "name", option.station().name()));
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            return List.of();
        }
        var typed = args[args.length - 1].toLowerCase(Locale.ROOT);
        var candidates = switch (args.length) {
            case 1 -> List.of("이용", "목록", "열기");
            case 2 -> args[0].equals("이용")
                    ? use.options(player).stream().map(option -> option.station().id()).toList() : List.<String>of();
            default -> List.<String>of();
        };
        return candidates.stream().filter(candidate -> candidate.toLowerCase(Locale.ROOT).startsWith(typed)).toList();
    }
}
