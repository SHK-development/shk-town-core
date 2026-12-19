package kr.shkworld.shktown.command.civil;

import kr.shkworld.shktown.core.civil.PoliceGear;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.civil.PoliceGearService;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * {@code /경찰장비 구매 <장비 ID>} (CIVIL-REQ-023). 경찰청장만 산다. 돈이 나가는 확인("공금에서 N원")은 메뉴가 같은 줄에서 한 번 더
 * 묻고, 이 명령이 곧 구매다. 탭 완성은 경찰청장에게만 살 수 있는 장비 ID를 보인다.
 */
public final class PoliceGearCommand implements TabExecutor {
    public static final String NAME = "경찰장비";
    private static final String BUY = "구매";

    private final JavaPlugin plugin;
    private final PoliceGearService service;
    private final Messages messages;

    public PoliceGearCommand(JavaPlugin plugin, PoliceGearService service, Messages messages) {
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
            sender.sendMessage(messages.get("police-gear.players-only"));
            return true;
        }
        if (args.length != 2 || !args[0].equals(BUY)) {
            player.sendMessage(messages.get("police-gear.usage"));
            return true;
        }
        service.buy(player, args[1]);
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || service.viewer(player) != PoliceGear.Viewer.CHIEF) {
            return List.of();
        }
        if (args.length == 1) {
            return BUY.startsWith(args[0]) ? List.of(BUY) : List.of();
        }
        if (args.length != 2 || !args[0].equals(BUY)) {
            return List.of();
        }
        var typed = args[1].toLowerCase(Locale.ROOT);
        return service.config().items().values().stream().filter(PoliceGear.Item::forSale).map(PoliceGear.Item::id)
                .filter(id -> id.startsWith(typed)).toList();
    }
}
