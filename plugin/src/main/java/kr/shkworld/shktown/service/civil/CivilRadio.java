package kr.shkworld.shktown.service.civil;

import io.papermc.paper.event.player.AsyncChatEvent;
import kr.shkworld.shktown.core.civil.CivilRules;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.service.item.Untradable;
import kr.shkworld.shktown.message.Messages;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerInteractEvent;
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
    /** 무전 채널: 기관과 명령 이름, 신규 시민 첫 접속 알림 여부, 출근 때 주는 무전기 아이템(비면 없음). */
    public record Channel(String agency, String command, boolean newcomerAlert, String item) {}

    private final JavaPlugin plugin;
    private final CivilService civil;
    private final Messages messages;
    /** 명령 이름 → 채널. */
    private volatile Map<String, Channel> channels;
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
            var item = node.getString("item", "").trim();
            if (result.put(command, new Channel(agency, command, node.getBoolean("newcomer-alert", false), item)) != null) {
                throw new IllegalArgumentException("radio 명령 이름이 겹칩니다: " + command);
            }
        }
        return result;
    }

    public void enable() {
        bindCommands();
        civil.onDutyEnd(this::dutyEnded);
        civil.onDutyStart(this::giveRadio);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    private void bindCommands() {
        for (var channel : channels.values()) {
            var command = Objects.requireNonNull(plugin.getCommand(channel.command()),
                    "plugin.yml에 없는 명령: " + channel.command());
            var executor = new RadioCommand(channel);
            command.setExecutor(executor);
            command.setTabCompleter(executor);
        }
    }

    /** 바꿀 채널을 확인한다. 명령은 plugin.yml에 있는 것만 쓸 수 있다. */
    public void checkReload(Map<String, Channel> next) {
        for (var name : next.keySet()) {
            if (plugin.getCommand(name) == null) {
                throw new IllegalArgumentException("radio: plugin.yml에 없는 명령 " + name);
            }
        }
    }

    /** 무전 채널을 바꾼다. 켜 둔 무전은 그 기관 채널이 남아 있으면 이어진다. 메인 스레드. */
    public void reload(Map<String, Channel> next) {
        for (var name : channels.keySet()) {
            if (!next.containsKey(name)) {
                var command = Objects.requireNonNull(plugin.getCommand(name));
                command.setExecutor(null);
                command.setTabCompleter(null);
            }
        }
        channels = Map.copyOf(next);
        listening.values().removeIf(agency -> channels.values().stream().noneMatch(c -> c.agency().equals(agency)));
        bindCommands();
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

    /**
     * 출근하면 그 기관 무전기를 준다(경찰 3장 나, 이미 있으면 주지 않음). 거래 불가로 표시하며, 퇴근 때는
     * {@code off-duty-items}로 회수한다. 인벤토리가 가득 차면 바닥에 떨어뜨리지 않고 명령으로 쓰라고 알린다.
     */
    private void giveRadio(Player player) {
        for (var channel : channels.values()) {
            if (channel.item().isEmpty() || !civil.working(player, channel.agency())) {
                continue;
            }
            for (var stack : player.getInventory().getContents()) {
                if (stack != null && channel.item().equals(CustomItems.id(stack))) {
                    return;
                }
            }
            ItemStack radio;
            try {
                radio = Untradable.mark(CustomItems.create(channel.item(), 1));
            } catch (RuntimeException e) {
                plugin.getLogger().warning("[무전] 무전기 아이템을 만들지 못했습니다 (CraftEngine 정의 확인): " + channel.item());
                return;
            }
            if (!player.getInventory().addItem(radio).isEmpty()) {
                messages.send(player, "civil.radio.item-no-space", "command", channel.command());
            }
            return;
        }
    }

    /** 무전기 우클릭 = 명령만 입력한 것과 같다(무전 채팅 켜기·끄기). */
    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || !event.getAction().isRightClick() || event.useItemInHand() == Event.Result.DENY) {
            return;
        }
        var id = CustomItems.id(event.getItem());
        if (id.isEmpty()) {
            return;
        }
        for (var channel : channels.values()) {
            if (id.equals(channel.item())) {
                event.setCancelled(true);
                toggle(event.getPlayer(), channel);
                return;
            }
        }
    }

    private void toggle(Player player, Channel channel) {
        var id = player.getUniqueId();
        if (channel.agency().equals(listening.get(id))) {
            listening.remove(id);
            messages.send(player, "civil.radio.disabled");
            return;
        }
        if (!civil.working(player, channel.agency())) {
            messages.send(player, "civil.radio.not-working");
            return;
        }
        listening.put(id, channel.agency());
        messages.send(player, "civil.radio.enabled", "command", channel.command());
    }

    private void dutyEnded(UUID id) {
        var agency = listening.remove(id);
        var player = plugin.getServer().getPlayer(id);
        if (agency != null && player != null) {
            messages.send(player, "civil.radio.off-duty");
        }
    }

    private void send(Player player, Channel channel, String text) {
        if (!civil.working(player, channel.agency())) {
            if (listening.remove(player.getUniqueId()) != null) {
                messages.send(player, "civil.radio.off-duty");
            } else {
                messages.send(player, "civil.radio.not-working");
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
                messages.send(sender, "civil.radio.players-only");
                return true;
            }
            if (args.length > 0) {
                send(player, channel, String.join(" ", args));
                return true;
            }
            toggle(player, channel);
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
            return List.of();
        }
    }
}
