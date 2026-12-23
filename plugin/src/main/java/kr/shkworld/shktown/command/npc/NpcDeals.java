package kr.shkworld.shktown.command.npc;

import kr.shkworld.shktown.message.Messages;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiConsumer;

/**
 * NPC 창에서만 하는 거래 (POLICIES-POL-093 ③). 창의 단추와 NPC는 콘솔로 거래를 부르고, 유저가 채팅에 직접 친 명령은 거래하지 않는다.
 * 그래서 납품 구역 같은 좌표를 따로 정하지 않아도 멀리서 거래할 수 없다.
 * <ul>
 *   <li>{@code shknpc <플레이어> <명령...>}: 그 플레이어로 이 플러그인의 명령을 실행한다 (예: {@code shknpc 이름 벌목 도끼구매}).
 *       각 명령은 {@link #refuses}로 이 경로인지 확인한다.</li>
 *   <li>{@code shkdeliver <플레이어> <라이센스 ID> <퀘스트>}: 일일 납품. 유저용 명령이 없다.</li>
 * </ul>
 * 두 명령 모두 콘솔이 아니면 아무 일도 하지 않는다. 메인 스레드에서만 쓴다.
 */
public final class NpcDeals {
    private final JavaPlugin plugin;
    private final Messages messages;
    private final Map<String, BiConsumer<Player, String>> deliveries = new HashMap<>();
    /** 지금 NPC 거래를 부르고 있는 플레이어. 명령을 실행하는 동안만 있다. */
    private UUID serving;

    public NpcDeals(JavaPlugin plugin, Messages messages) {
        this.plugin = plugin;
        this.messages = messages;
    }

    public void enable() {
        bind("shknpc", this::deal);
        bind("shkdeliver", this::deliver);
    }

    /** 납품을 받는 직업을 등록한다. handler는 플레이어와 퀘스트 이름을 받는다. */
    public void delivery(String licenseId, BiConsumer<Player, String> handler) {
        deliveries.put(licenseId, handler);
    }

    /** NPC를 거치지 않은 거래면 안내하고 true. 명령을 받은 즉시(비동기 조회 전에) 부른다. */
    public boolean refuses(Player player) {
        if (player.getUniqueId().equals(serving)) {
            return false;
        }
        messages.send(player, "npc.only");
        return true;
    }

    private void deal(Player player, String[] args) {
        var command = plugin.getCommand(args[1]);
        if (command == null) {
            plugin.getLogger().warning("[NPC 거래] 없는 명령: " + args[1]);
            return;
        }
        serving = player.getUniqueId();
        try {
            command.execute(player, command.getName(), Arrays.copyOfRange(args, 2, args.length));
        } finally {
            serving = null;
        }
    }

    private void deliver(Player player, String[] args) {
        var handler = args.length == 3 ? deliveries.get(args[1]) : null;
        if (handler == null) {
            plugin.getLogger().warning("[NPC 거래] 납품을 받지 않는 직업이거나 형식이 잘못됐습니다: " + String.join(" ", args));
            messages.send(player, "common.not-ready");
            return;
        }
        handler.accept(player, args[2]);
    }

    private void bind(String name, BiConsumer<Player, String[]> handler) {
        Objects.requireNonNull(plugin.getCommand(name), "plugin.yml에 없는 명령: " + name)
                .setExecutor((CommandSender sender, Command command, String label, String[] args) -> {
                    if (!(sender instanceof ConsoleCommandSender) || args.length < 2) {
                        return true;
                    }
                    var player = plugin.getServer().getPlayerExact(args[0]);
                    if (player != null) {
                        handler.accept(player, args);
                    }
                    return true;
                });
    }
}
