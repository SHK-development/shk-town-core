package kr.shkworld.shktown.service.navigation;

import kr.shkworld.shktown.core.navigation.NavCategory;
import kr.shkworld.shktown.core.navigation.NavDestination;
import kr.shkworld.shktown.core.navigation.NavDestinations;
import kr.shkworld.shktown.message.Messages;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 내비 (navigation.md). 목적지는 {@code plugins/SHKTown/navigation.yml}에서 읽는다. 상태는 메인 스레드에서 바꾼다.
 *
 * <p>Core는 목적지 설정, 도착 판정, 상태 값(거리·방향)까지만 한다. 화면 안내 방식(HUD·액션바 등)은 UI가 상태 값으로
 * 정한다 (NAV-OPEN-001).
 */
public final class Navigation implements Listener {
    static final String ADMIN_PERMISSION = "shktown.nav.admin";
    private static final long CHECK_PERIOD_TICKS = 10;
    private static final int LIST_LIMIT = 20;

    private final JavaPlugin plugin;
    private final Messages messages;
    private final kr.shkworld.shktown.config.location.Locations locations;
    private final File file;
    private volatile NavDestinations destinations = NavDestinations.empty();
    private volatile double arrivalRadius = 5;
    private final Map<UUID, NavDestination> active = new ConcurrentHashMap<>();
    /** BetterHud 안내 팝업 (NAV-OPEN-001, UI/UX 7663a3a): 화면 위 가운데 한 줄, 값은 nav_arrow·target·distance. */
    static final String POPUP = "shk_nav";
    /** 팝업 지속 시간(UI 설정 72000틱=1시간)이 끝나기 전에 다시 띄운다 (체력 HUD와 같은 방식, UI/UX 2026-12-17). */
    private static final long POPUP_REFRESH_TICKS = 20L * 60 * 50;
    /** 팝업을 띄운 플레이어 (메인 스레드). */
    private final java.util.Set<UUID> popupShown = new java.util.HashSet<>();
    /** navigation.yml 밖에서 오는 목적지 (알바 자리, T-CORE-045). 파일 항목 뒤에 읽어 같은 ID면 파일이 이긴다. */
    private java.util.function.Supplier<List<? extends Map<?, ?>>> extra = List::of;
    /** HUD 개인 설정(ui.hud). 설정 기능이 없으면 모두 켜짐. */
    private java.util.function.Predicate<UUID> hudEnabled = id -> true;

    private final kr.shkworld.shktown.service.audit.AdminAudit audit;

    public Navigation(JavaPlugin plugin, Messages messages, kr.shkworld.shktown.config.location.Locations locations,
                      kr.shkworld.shktown.service.audit.AdminAudit audit) {
        this.audit = audit;
        this.plugin = plugin;
        this.messages = messages;
        this.locations = locations;
        this.file = new File(plugin.getDataFolder(), "navigation.yml");
    }

    /** 파일 밖 목적지를 붙인다. {@link #enable} 다음 틱의 첫 읽기 전에 부르면 처음부터 들어간다. 메인 스레드. */
    public void extra(java.util.function.Supplier<List<? extends Map<?, ?>>> extra) {
        this.extra = Objects.requireNonNull(extra);
    }

    /** 지금 읽어 둔 내비 목적지 (교통 택시 목적지가 쓴다). 다시 읽으면 새 값을 돌려준다. */
    public NavDestinations destinations() {
        return destinations;
    }

    public void enable() {
        if (!file.exists()) {
            plugin.saveResource("navigation.yml", false);
        }
        // 다른 플러그인(Multiverse 등)이 불러오는 월드까지 보이도록 모든 플러그인이 켜진 다음 틱에 읽는다.
        plugin.getServer().getScheduler().runTask(plugin, () -> reload(plugin.getServer().getConsoleSender()));
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::checkArrivals, CHECK_PERIOD_TICKS, CHECK_PERIOD_TICKS);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::refreshPopups, POPUP_REFRESH_TICKS, POPUP_REFRESH_TICKS);
        Objects.requireNonNull(plugin.getCommand("내비"), "plugin.yml에 없는 명령: 내비")
                .setExecutor((sender, command, label, args) -> {
                    command(sender, args);
                    return true;
                });
        Objects.requireNonNull(plugin.getCommand("shknav"), "plugin.yml에 없는 명령: shknav")
                .setExecutor((sender, command, label, args) -> {
                    admin(sender, args);
                    return true;
                });
    }

    /**
     * 파일을 다시 읽는다. {@code ref:} 목적지가 최신 locations.yml을 쓰도록 위치 레지스트리도 다시 읽는다 (LOC-REQ-009).
     * 진행 중인 안내는 같은 ID가 남아 있으면 새 좌표로, 없어졌으면 끝낸다.
     */
    private void reload(CommandSender sender) {
        locations.reload();
        var yaml = YamlConfiguration.loadConfiguration(file);
        double radius = yaml.getDouble("arrival-radius", 5);
        if (radius <= 0) {
            plugin.getLogger().warning("navigation.yml arrival-radius는 0보다 커야 합니다 (" + radius + "). 5를 씁니다.");
            radius = 5;
        }
        var entries = new java.util.ArrayList<Map<?, ?>>(yaml.getMapList("destinations"));
        entries.addAll(extra.get());
        var loaded = NavDestinations.parse(entries,
                world -> plugin.getServer().getWorld(world) != null, locations.registry());
        loaded.warnings().forEach(warning -> plugin.getLogger().warning("navigation.yml " + warning));
        arrivalRadius = radius;
        destinations = loaded;
        for (var entry : active.entrySet()) {
            var updated = loaded.find(entry.getValue().id());
            if (updated.isPresent()) {
                entry.setValue(updated.get());
            } else {
                active.remove(entry.getKey());
                hidePopup(entry.getKey());
            }
        }
        var summary = "내비 목적지 " + loaded.size() + "개를 읽었습니다 (경고 " + loaded.warnings().size() + "개).";
        plugin.getLogger().info(summary);
        if (sender instanceof Player) {
            sender.sendMessage(summary);
        }
    }

    // ---------------------------------------------------------------- 명령

    private void command(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(messages.get("common.player-only"));
            return;
        }
        if (args.length == 0) {
            var current = active.get(player.getUniqueId());
            player.sendMessage(current == null ? messages.get("navigation.usage")
                    : messages.get("navigation.current", "name", current.name(), "distance", distanceText(player, current)));
            return;
        }
        if (args.length == 1 && args[0].equals("취소")) {
            boolean cancelled = active.remove(player.getUniqueId()) != null;
            hidePopup(player.getUniqueId());
            player.sendMessage(messages.get(cancelled ? "navigation.cancelled" : "navigation.none"));
            return;
        }
        if (args.length == 2 && (args[0].equalsIgnoreCase("nearest") || args[0].equals("가까운"))) {
            var category = NavCategory.parse(args[1]);
            if (category.isEmpty()) {
                player.sendMessage(messages.get("navigation.unknown-category", "categories", categories()));
                return;
            }
            var location = player.getLocation();
            var nearest = destinations.nearby(category.get(), player.getWorld().getName(),
                    location.getX(), location.getY(), location.getZ());
            if (nearest.isEmpty()) {
                player.sendMessage(messages.get("navigation.none-nearby"));
                return;
            }
            start(player, nearest.get(0));
            return;
        }
        if (args.length == 1) {
            var destination = destinations.find(args[0]);
            if (destination.isEmpty()) {
                player.sendMessage(messages.get("navigation.unknown", "id", args[0]));
                return;
            }
            start(player, destination.get());
            return;
        }
        player.sendMessage(messages.get("navigation.usage"));
    }

    private void start(Player player, NavDestination destination) {
        if (!player.getWorld().getName().equals(destination.world())) {
            player.sendMessage(messages.get("navigation.other-world", "name", destination.name()));
            return;
        }
        active.put(player.getUniqueId(), destination);
        showPopup(player);
        player.sendMessage(messages.get("navigation.started", "name", destination.name(),
                "distance", distanceText(player, destination)));
    }

    private void admin(CommandSender sender, String[] args) {
        if (!sender.hasPermission(ADMIN_PERMISSION)) {
            sender.sendMessage(messages.get("common.no-permission"));
            return;
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("reload")) {
            var request = audit.request(sender, "nav.reload", args, 1);
            if (request != null) {
                int before = destinations.all().size();
                reload(sender);
                audit.recordAsync(request.done(null, "navigation.yml", "내비 목적지 다시 읽기", before + "개",
                        destinations.all().size() + "개"));
            }
            return;
        }
        if (args.length == 1 && args[0].equalsIgnoreCase("list")) {
            var all = destinations.all();
            sender.sendMessage("내비 목적지 " + all.size() + "개 (도착 반경 " + arrivalRadius + ")");
            all.stream().limit(LIST_LIMIT).forEach(destination -> sender.sendMessage("- " + destination.id() + " "
                    + destination.name() + " [" + destination.category().id()
                    + (destination.sub().isEmpty() ? "" : "/" + destination.sub()) + "] " + destination.world() + " "
                    + (int) destination.x() + "," + (int) destination.y() + "," + (int) destination.z()));
            if (all.size() > LIST_LIMIT) {
                sender.sendMessage("... " + (all.size() - LIST_LIMIT) + "개 더");
            }
            return;
        }
        sender.sendMessage("/shknav reload <사유...> | list");
    }

    // ---------------------------------------------------------------- 도착

    private void checkArrivals() {
        double limit = arrivalRadius * arrivalRadius;
        for (var entry : active.entrySet()) {
            var player = plugin.getServer().getPlayer(entry.getKey());
            var destination = entry.getValue();
            if (player == null || !player.getWorld().getName().equals(destination.world())) {
                continue;
            }
            var location = player.getLocation();
            if (destination.distanceSquared(location.getX(), location.getY(), location.getZ()) <= limit
                    && active.remove(entry.getKey(), destination)) {
                hidePopup(entry.getKey());
                player.sendMessage(messages.get("navigation.arrived", "name", destination.name()));
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        active.remove(event.getPlayer().getUniqueId());
        hidePopup(event.getPlayer().getUniqueId());
    }

    // ---------------------------------------------------------------- 안내 팝업

    /** HUD 개인 설정 판정을 연결한다. */
    public void hud(java.util.function.Predicate<UUID> enabled) {
        this.hudEnabled = Objects.requireNonNull(enabled);
    }

    /** HUD 설정을 다시 켜면 안내 중일 때 팝업을 띄운다. */
    public void showHud(Player player) {
        if (active.containsKey(player.getUniqueId())) {
            showPopup(player);
        }
    }

    /** HUD 설정을 끄면 팝업을 걷는다 (안내와 채팅 알림은 그대로). */
    public void hideHud(Player player) {
        hidePopup(player.getUniqueId());
    }

    private void showPopup(Player player) {
        var server = plugin.getServer();
        if (popupShown.contains(player.getUniqueId()) || !server.getPluginManager().isPluginEnabled("BetterHud")
                || !hudEnabled.test(player.getUniqueId())) {
            return;
        }
        try {
            if (server.dispatchCommand(server.getConsoleSender(), "hud popup show " + player.getName() + " " + POPUP)) {
                popupShown.add(player.getUniqueId());
            }
        } catch (RuntimeException error) {
            plugin.getLogger().log(java.util.logging.Level.WARNING, "내비 HUD 팝업을 띄우지 못했습니다: " + player.getName(), error);
        }
    }

    /** 숨겼다가 띄워 지속 시간을 새로 시작한다. */
    private void refreshPopups() {
        for (var id : new java.util.ArrayList<>(popupShown)) {
            var player = plugin.getServer().getPlayer(id);
            hidePopup(id);
            if (player != null && active.containsKey(id)) {
                showPopup(player);
            }
        }
    }

    private void hidePopup(UUID id) {
        if (!popupShown.remove(id)) {
            return;
        }
        var server = plugin.getServer();
        var player = server.getPlayer(id);
        if (player == null || !server.getPluginManager().isPluginEnabled("BetterHud")) {
            return;
        }
        try {
            server.dispatchCommand(server.getConsoleSender(), "hud popup hide " + player.getName() + " " + POPUP);
        } catch (RuntimeException error) {
            plugin.getLogger().log(java.util.logging.Level.WARNING, "내비 HUD 팝업을 닫지 못했습니다: " + player.getName(), error);
        }
    }

    // ---------------------------------------------------------------- 상태 값

    /**
     * params 전체({@code nav_...}). 모르는 키는 null.
     * <ul>
     *   <li>안내 중: {@code nav_active}(true/false), {@code nav_target}(이름), {@code nav_target_id}, {@code nav_distance}
     *       (블록, 정수, 다른 월드면 빈 값), {@code nav_arrow}(시선 기준 8방향 화살표)</li>
     *   <li>목록: {@code nav_<분류>_count}, {@code nav_<분류>_<n>_id|name|sub|distance} (같은 월드, 가까운 순)</li>
     * </ul>
     */
    public String placeholder(OfflinePlayer offline, String params) {
        var key = params.substring("nav_".length());
        var player = offline.getPlayer();
        var current = player == null ? null : active.get(player.getUniqueId());
        switch (key) {
            case "active":
                return String.valueOf(current != null);
            case "target":
                return current == null ? "" : current.name();
            case "target_id":
                return current == null ? "" : current.id();
            case "distance":
                return current == null || player == null ? "" : distanceText(player, current);
            case "arrow":
                if (current == null || player == null || !player.getWorld().getName().equals(current.world())) {
                    return "";
                }
                var location = player.getLocation();
                return NavDestinations.arrow(current.x() - location.getX(), current.z() - location.getZ(),
                        location.getYaw());
            default:
                break;
        }
        var parts = key.split("_");
        var category = NavCategory.parse(parts[0]);
        if (category.isEmpty() || parts.length < 2) {
            return null;
        }
        if (player == null) {
            return "";
        }
        var location = player.getLocation();
        var list = destinations.nearby(category.get(), player.getWorld().getName(), location.getX(), location.getY(),
                location.getZ());
        if (parts.length == 2 && parts[1].equals("count")) {
            return String.valueOf(list.size());
        }
        if (parts.length != 3) {
            return null;
        }
        int index;
        try {
            index = Integer.parseInt(parts[1]);
        } catch (NumberFormatException e) {
            return null;
        }
        if (index < 1) {
            return null;
        }
        if (index > list.size()) {
            return "";
        }
        var destination = list.get(index - 1);
        return switch (parts[2]) {
            case "id" -> destination.id();
            case "name" -> destination.name();
            case "sub" -> destination.sub();
            case "distance" -> distanceText(player, destination);
            default -> null;
        };
    }

    private static String distanceText(Player player, NavDestination destination) {
        if (!player.getWorld().getName().equals(destination.world())) {
            return "";
        }
        var location = player.getLocation();
        return String.valueOf(Math.round(Math.sqrt(destination.distanceSquared(location.getX(), location.getY(),
                location.getZ()))));
    }

    private static String categories() {
        return String.join(", ", java.util.Arrays.stream(NavCategory.values()).map(NavCategory::id).toList());
    }
}
