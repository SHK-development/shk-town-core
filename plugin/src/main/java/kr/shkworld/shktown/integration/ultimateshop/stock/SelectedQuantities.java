package kr.shkworld.shktown.integration.ultimateshop.stock;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 화면에서 선택한 수량. 합계 표시용이며 거래 수량의 근거로 쓰지 않는다.
 *
 * <p>Glyphwork가 메뉴 변수를 PlaceholderAPI보다 나중에 치환해서 수량을 placeholder에 넣을 수 없다.
 * 그래서 화면이 {@code shkshopqty <플레이어> <수량>}을 콘솔로 실행해 알려 준다.
 */
public final class SelectedQuantities implements CommandExecutor {

    static final int MAX = 720; // 인벤토리 36칸 x 세트 20개

    private final Map<UUID, Integer> quantities = new HashMap<>();

    public int get(UUID player) {
        return quantities.getOrDefault(player, 0);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof ConsoleCommandSender) || args.length < 1) {
            return true;
        }

        Player player = Bukkit.getPlayerExact(args[0]);

        if (player != null) {
            quantities.put(player.getUniqueId(), parse(args.length == 2 ? args[1] : ""));
        }

        return true;
    }

    /** 숫자가 아니면 0, 범위를 벗어나면 0~720으로 맞춘다. */
    static int parse(String input) {
        try {
            return Math.max(0, Math.min(MAX, Integer.parseInt(input)));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
