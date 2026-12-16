package kr.shkworld.shktown.service.civil;

import io.papermc.paper.event.player.AsyncChatEvent;
import kr.shkworld.shktown.core.civil.CivilRules;
import kr.shkworld.shktown.message.Messages;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 기관 무전 (civil-service.md 3-2, 2단계 [초안 기획서 기준]: 경찰 3장 라 {@code /경찰무전}, 시청 3장 다 {@code /시청무전}).
 *
 * <ul>
 *   <li>그 기관에서 근무 중(출근 또는 기관장)인 사람만 말하고 듣는다.</li>
 *   <li>명령만 치면 무전 채팅을 켜고 끈다. 켜져 있으면 일반 채팅이 무전으로 간다. 명령 뒤에 문장을 쓰면 그 한 줄만 보낸다 [임시].</li>
 *   <li>퇴근·접속 종료로 근무가 끝나면 무전을 끈다.</li>
 *   <li>다른 기능(위험 단계 경보, 신규 시민 첫 접속 알림)은 {@link #broadcast}로 같은 채널에 보낸다.</li>
 * </ul>
 * 채팅 가로채기만 비동기 스레드에서 일어나며, 켜짐 여부만 보고 취소한 뒤 실제 전달은 메인 스레드에서 한다.
 */
public final class CivilRadio implements Listener {
    /** 무전 채널: 기관과 명령 이름, 신규 시민 첫 접속 알림 여부. */
    public record Channel(String agency, String command, boolean newcomerAlert) {}

    private final JavaPlugin plugin;
    private final CivilService civil;
    private final Messages messages;
    /** 명령 이름 → 채널. */
    private final Map<String, Channel> channels;
    /** 무전 채팅을 켠 사람과 그 기관. 채팅 이벤트(비동기)에서 읽는다. */
    private final Map<UUID, String> listening = new ConcurrentHashMap<>();

    public CivilRadio(JavaPlugin plugin, CivilService civil, Messages messages, Map<String, Channel> channels) {
        this.plugin = plugin;
        this.civil = civil;
        this.messages = messages;
        this.channels = Map.copyOf(channels);
    }

    /**
     * civil-service.yml의 {@code radio} 구역. 없으면 무전 없음.
     *
     * @throws IllegalArgumentException 근무 기관이 아니거나 명령 이름이 비었거나 겹칠 때
     */
    public static Map<String, Channel> parse(ConfigurationSection section, CivilRules rules) {
        var result = new LinkedHashMap<String, Channel>();
        if (section == null) {
            return result;
        }
        for (var agency : section.getKeys(false)) {
            var node = section.getConfigurationSection(agency);
            if (node == null) {
                throw new IllegalArgumentException("radio." + agency + "는 구역이어야 합니다");
            }
            if (rules.agency(agency).flatMap(CivilRules.Agency::duty).isEmpty()) {
                throw new IllegalArgumentException("radio." + agency + ": 근무하는 기관이 아닙니다");
            }
            var command = node.getString("command", "").trim();
            if (command.isEmpty()) {
                throw new IllegalArgumentException("radio." + agency + ".command가 비었습니다");
            }
            if (result.put(command, new Channel(agency, command, node.getBoolean("newcomer-alert", false))) != null) {
                throw new IllegalArgumentException("radio 명령 이름이 겹칩니다: " + command);
            }
        }
        return result;
    }

    public void enable() {
        for (var channel : channels.values()) {
            var command = Objects.requireNonNull(plugin.getCommand(channel.command()),
                    "plugin.yml에 없는 명령: " + channel.command());
            var executor = new RadioCommand(channel);
            command.setExecutor(executor);
            command.setTabCompleter(executor);
        }
        civil.onDutyEnd(this::dutyEnded);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    /** 그 기관 무전으로 보낸다 (근무 중인 사람 모두). 메인 스레드에서 부른다. */
    public void broadcast(String agency, Component message) {
        for (var player : plugin.getServer().getOnlinePlayers()) {
            if (civil.working(player, agency)) {
                player.sendMessage(message);
            }
        }
        plugin.getLogger().info("[무전] " + agency + ": " + PlainTextComponentSerializer.plainText().serialize(message));
    }

    private void dutyEnded(UUID id) {
        var agency = listening.remove(id);
        var player = plugin.getServer().getPlayer(id);
        if (agency != null && player != null) {
            player.sendMessage(messages.get("civil.radio.off-duty"));
        }
    }

    private void send(Player player, Channel channel, String text) {
        if (!civil.working(player, channel.agency())) {
            if (listening.remove(player.getUniqueId()) != null) {
                player.sendMessage(messages.get("civil.radio.off-duty"));
            } else {
                player.sendMessage(messages.get("civil.radio.not-working"));
            }
            return;
        }
        var session = civil.session(player.getUniqueId()).orElseThrow();
        broadcast(channel.agency(), messages.get("civil.radio.message", "agency", session.agency().name(),
                "rank", session.rank().name(), "player", player.getName(), "message", text));
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onChat(AsyncChatEvent event) {
        var player = event.getPlayer();
        var agency = listening.get(player.getUniqueId());
        if (agency == null) {
            return;
        }
        // 일반 채팅으로 새지 않게 여기서 막고, 근무 확인과 전달은 메인 스레드에서 한다 (예약 순서대로라 말 순서가 유지된다).
        event.setCancelled(true);
        var text = PlainTextComponentSerializer.plainText().serialize(event.message());
        var channel = channels.values().stream().filter(c -> c.agency().equals(agency)).findFirst();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (player.isOnline() && channel.isPresent()) {
                send(player, channel.get(), text);
            }
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        var player = event.getPlayer();
        if (player.hasPlayedBefore()) {
            return;
        }
        for (var channel : channels.values()) {
            if (channel.newcomerAlert()) {
                broadcast(channel.agency(), messages.get("civil.radio.newcomer", "player", player.getName()));
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        listening.remove(event.getPlayer().getUniqueId());
    }

    private final class RadioCommand implements TabExecutor {
        private final Channel channel;

        RadioCommand(Channel channel) {
            this.channel = channel;
        }

        @Override
        public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(messages.get("civil.radio.players-only"));
                return true;
            }
            if (args.length > 0) {
                send(player, channel, String.join(" ", args));
                return true;
            }
            var id = player.getUniqueId();
            if (channel.agency().equals(listening.get(id))) {
                listening.remove(id);
                player.sendMessage(messages.get("civil.radio.disabled"));
                return true;
            }
            if (!civil.working(player, channel.agency())) {
                player.sendMessage(messages.get("civil.radio.not-working"));
                return true;
            }
            listening.put(id, channel.agency());
            player.sendMessage(messages.get("civil.radio.enabled", "command", channel.command()));
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
            return List.of();
        }
    }
}
