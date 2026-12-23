package kr.shkworld.shktown.command.civil;

import kr.shkworld.shktown.command.npc.NpcDeals;
import kr.shkworld.shktown.core.civil.PoliceGear;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.civil.PoliceGearService;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Objects;

/**
 * {@code /경찰장비 구매 <장비 ID>} (CIVIL-REQ-023). 경찰청장만 산다. 돈이 나가는 확인("공금에서 N원")은 메뉴가 같은 줄에서 한 번 더
 * 묻고, 이 명령이 곧 구매다. 메뉴로만 산다 ({@link NpcDeals}).
 */
public final class PoliceGearCommand implements CommandExecutor {
    public static final String NAME = "경찰장비";
    private static final String BUY = "구매";

    private final JavaPlugin plugin;
    private final PoliceGearService service;
    private final Messages messages;
    private final NpcDeals npc;

    public PoliceGearCommand(JavaPlugin plugin, PoliceGearService service, Messages messages, NpcDeals npc) {
        this.plugin = plugin;
        this.service = service;
        this.messages = messages;
        this.npc = npc;
    }

    public void enable() {
        var command = Objects.requireNonNull(plugin.getCommand(NAME), "plugin.yml에 " + NAME + " 명령이 없습니다");
        command.setExecutor(this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "police-gear.players-only");
            return true;
        }
        if (args.length != 2 || !args[0].equals(BUY)) {
            messages.send(player, "police-gear.usage");
            return true;
        }
        if (!npc.refuses(player)) {
            service.buy(player, args[1]);
        }
        return true;
    }
}
