package kr.shkworld.shktown.service.navigation;

import kr.shkworld.shktown.core.navigation.NavCategory;
import kr.shkworld.shktown.core.navigation.NavDestination;
import kr.shkworld.shktown.core.navigation.NavDestinations;
import kr.shkworld.shktown.core.navigation.NavGuide;
import kr.shkworld.shktown.core.navigation.NavIslands;
import kr.shkworld.shktown.message.Messages;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.title.Title;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * 내비 (navigation.md). 목적지는 {@code plugins/SHKTown/navigation.yml}에서 읽는다. 상태는 메인 스레드에서 바꾼다.
 *
 * <p>화면 위 안내(HUD)는 UI가 상태 값(거리·방향)으로 그린다 (NAV-OPEN-001). Core는 목적지 파티클과 도착 제목을 보낸다.
 */
public final class Navigation implements Listener {
    static final String ADMIN_PERMISSION = "shktown.nav.admin";
    private static final long CHECK_PERIOD_TICKS = 10;
    private static final int LIST_LIMIT = 20;
    private static final Title.Times ARRIVAL_TIMES =
            Title.Times.times(Duration.ofMillis(200), Duration.ofMillis(1500), Duration.ofMillis(300));

    private final JavaPlugin plugin;
    private final Messages messages;
    private final kr.shkworld.shktown.config.location.Locations locations;
    private final File file;
    private volatile NavDestinations destinations = NavDestinations.empty();
    private volatile double arrivalRadius = 5;
    private volatile DestinationEffect effect = DestinationEffect.OFF;
    /** 두 섬을 나누는 기준 (navigation.yml island-border-x). */
    private volatile NavIslands islands = NavIslands.BY_WORLD;
    private final Map<UUID, NavDestination> active = new ConcurrentHashMap<>();
    /** BetterHud 안내 팝업 (NAV-OPEN-001, UI/UX 7663a3a): 화면 위 가운데 한 줄, 값은 nav_arrow·target·distance. */
    static final String POPUP = "shk_nav";
    /** 팝업 지속 시간(UI 설정 72000틱=1시간)이 끝나기 전에 다시 띄운다 (체력 HUD와 같은 방식, UI/UX 2026-12-17). */
    private static final long POPUP_REFRESH_TICKS = 20L * 60 * 50;
    /** 팝업을 띄운 플레이어 (메인 스레드). */
    private final java.util.Set<UUID> popupShown = new java.util.HashSet<>();
    /** navigation.yml 밖에서 오는 목적지 (교통 정류장, 알바 자리 T-CORE-045). 같은 ID가 앞에 있으면 넣지 않는다: 파일, 붙인 순서. */
    private final List<java.util.function.Supplier<List<? extends Map<?, ?>>>> extras = new java.util.ArrayList<>();
    /**
     * 플레이어가 있는 섬에서 섬 간 이동이 되는 수단(기차·택시)의 가장 가까운 승강장. 목적지가 다른 섬에 있을 때 대신
     * 안내할 곳이다 (POL-102, POL-104: 버스 정류장은 섬 간 이동이 안 되므로 가리키지 않는다). 교통이 꺼져 있으면 늘 비어 있다.
     */
    private Function<Location, Optional<NavGuide.Waypoint>> stations = location -> Optional.empty();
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
        extras.add(Objects.requireNonNull(extra));
    }

    /** 파일 밖 목적지({@link #extra})가 바뀌었을 때 목적지를 다시 읽는다. 메인 스레드. */
    public void refresh() {
        reload(plugin.getServer().getConsoleSender());
    }

    /** 다른 섬 목적지 대신 안내할 정류장 찾기를 연결한다 (교통 설정, SHKTown에서). 메인 스레드. */
    public void stations(Function<Location, Optional<NavGuide.Waypoint>> stations) {
        this.stations = Objects.requireNonNull(stations);
    }

    /** 지금 읽어 둔 내비 목적지 (교통 택시 목적지가 쓴다). 다시 읽으면 새 값을 돌려준다. */
    public NavDestinations destinations() {
        return destinations;
    }

    /** 지금 읽어 둔 섬 기준. 다시 읽으면 새 값을 돌려준다. */
    public NavIslands islands() {
        return islands;
    }

    public void enable() {
        if (!file.exists()) {
            plugin.saveResource("navigation.yml", false);
        }
        // 다른 플러그인(Multiverse 등)이 불러오는 월드까지 보이도록 모든 플러그인이 켜진 다음 틱에 읽는다.
        plugin.getServer().getScheduler().runTask(plugin, () -> reload(plugin.getServer().getConsoleSender()));
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::guideActive, CHECK_PERIOD_TICKS, CHECK_PERIOD_TICKS);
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
        // 대표님 PC의 navigation.yml은 현장 파일이라 업데이트가 고치지 않는다. 나중에 생긴 줄(섬 경계, 공통 목적지)은 JAR 기본값을 쓴다.
        yaml.setDefaults(YamlConfiguration.loadConfiguration(
                new InputStreamReader(Objects.requireNonNull(plugin.getResource("navigation.yml")), StandardCharsets.UTF_8)));
        double radius = yaml.getDouble("arrival-radius", 5);
        if (radius <= 0) {
            plugin.getLogger().warning("navigation.yml arrival-radius는 0보다 커야 합니다 (" + radius + "). 5를 씁니다.");
            radius = 5;
        }
        var entries = new java.util.ArrayList<Map<?, ?>>(yaml.getMapList("destinations"));
        var written = new java.util.HashMap<String, Integer>();
        for (int i = 0; i < entries.size(); i++) {
            written.putIfAbsent(idKey(entries.get(i)), i);
        }
        // 여러 서버가 함께 쓰는 기본 목적지. 아직 자리를 찍지 않은 곳은 경고 없이 뺀다.
        var common = yaml.getMapList("common").stream()
                .filter(entry -> locations.registry().point(String.valueOf(entry.get("ref"))).isPresent()).toList();
        for (var extra : Stream.<List<? extends Map<?, ?>>>concat(Stream.of(common), extras.stream().map(java.util.function.Supplier::get)).toList()) {
            for (var entry : extra) {
                var index = written.putIfAbsent(idKey(entry), entries.size());
                if (index == null) {
                    entries.add(entry);
                } else if (entry.containsKey(NavDestinations.GROUPS)) {
                    // 파일에 직접 적은 정류장도 목록에서는 노선별로 묶이게 한다. 이름과 위치는 파일의 것을 쓴다.
                    var merged = new java.util.LinkedHashMap<Object, Object>(entries.get(index));
                    merged.put(NavDestinations.GROUPS, entry.get(NavDestinations.GROUPS));
                    entries.set(index, merged);
                }
            }
        }
        var loaded = NavDestinations.parse(entries,
                world -> plugin.getServer().getWorld(world) != null, locations.registry());
        loaded.warnings().forEach(warning -> plugin.getLogger().warning("navigation.yml " + warning));
        arrivalRadius = radius;
        effect = DestinationEffect.parse(yaml, warning -> plugin.getLogger().warning("navigation.yml " + warning));
        var border = yaml.get("island-border-x");
        if (!(border instanceof Number) && !"".equals(border)) {
            plugin.getLogger().warning("navigation.yml island-border-x가 숫자가 아니어서 섬을 월드로만 나눕니다: " + border);
        }
        islands = border instanceof Number number ? new NavIslands(OptionalDouble.of(number.doubleValue())) : NavIslands.BY_WORLD;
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

    private static String idKey(Map<?, ?> entry) {
        return String.valueOf(entry.get("id")).toLowerCase(Locale.ROOT);
    }

    // ---------------------------------------------------------------- 명령

    private void command(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "common.player-only");
            return;
        }
        if (args.length == 0) {
            var current = active.get(player.getUniqueId());
            if (current == null) {
                messages.send(player, "navigation.usage");
            } else {
                messages.show(player, guideMessage(player, current, "navigation.current"));
            }
            return;
        }
        if (args.length == 1 && args[0].equals("취소")) {
            boolean cancelled = active.remove(player.getUniqueId()) != null;
            hidePopup(player.getUniqueId());
            messages.send(player, cancelled ? "navigation.cancelled" : "navigation.none");
            return;
        }
        if (args.length == 2 && (args[0].equalsIgnoreCase("nearest") || args[0].equals("가까운"))) {
            var category = NavCategory.parse(args[1]);
            if (category.isEmpty()) {
                messages.send(player, "navigation.unknown-category", "categories", categories());
                return;
            }
            var location = player.getLocation();
            var nearest = destinations.nearby(category.get(), islands, player.getWorld().getName(),
                    location.getX(), location.getY(), location.getZ());
            if (nearest.isEmpty()) {
                messages.send(player, "navigation.none-nearby");
                return;
            }
            start(player, nearest.get(0).destination());
            return;
        }
        if (args.length == 1) {
            var location = player.getLocation();
            var destination = destinations.resolve(args[0], islands, player.getWorld().getName(), location.getX(),
                    location.getY(), location.getZ());
            if (destination.isEmpty()) {
                messages.send(player, "navigation.unknown", "id", args[0]);
                return;
            }
            start(player, destination.get());
            return;
        }
        messages.send(player, "navigation.usage");
    }

    /** 다른 섬 목적지도 안내를 시작한다. 그 섬에 들어올 때까지는 이 섬의 가까운 기차역을 가리킨다. */
    private void start(Player player, NavDestination destination) {
        active.put(player.getUniqueId(), destination);
        showPopup(player);
        messages.show(player, guideMessage(player, destination, "navigation.started"));
    }

    /** 안내 시작·현재 안내 문구. 같은 섬이면 목적지까지, 다른 섬이면 정류장까지(또는 정류장이 없다는) 문구. */
    private net.kyori.adventure.text.Component guideMessage(Player player, NavDestination destination, String sameIslandKey) {
        var target = target(player, destination);
        return switch (target.kind()) {
            case DESTINATION -> messages.get(sameIslandKey, "name", destination.name(),
                    "distance", distanceText(player, target));
            case STATION -> messages.get("navigation.other-world-station", "name", destination.name(),
                    "station", target.point().orElseThrow().name(), "distance", distanceText(player, target));
            case NONE -> messages.get("navigation.other-world", "name", destination.name());
        };
    }

    private void admin(CommandSender sender, String[] args) {
        if (!sender.hasPermission(ADMIN_PERMISSION)) {
            messages.send(sender, "common.no-permission");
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

    /** 안내 중인 사람마다 도착했으면 안내를 끝내고, 아니면 안내 지점의 효과를 보여 준다. */
    private void guideActive() {
        for (var entry : active.entrySet()) {
            var player = plugin.getServer().getPlayer(entry.getKey());
            var destination = entry.getValue();
            if (player == null) {
                continue;
            }
            if (!arrived(player, destination)) {
                if (effect.enabled()) {
                    target(player, destination).point().ifPresent(point -> effect.show(player, point));
                }
            } else if (active.remove(entry.getKey(), destination)) {
                hidePopup(entry.getKey());
                messages.send(player, "navigation.arrived", "name", destination.name());
                player.showTitle(Title.title(messages.get("navigation.arrived-title"),
                        messages.get("navigation.arrived-subtitle", "name", destination.name()), ARRIVAL_TIMES));
            }
        }
    }

    /** 목적지와 같은 월드에서만 도착을 판정한다. 다른 월드의 정류장 근처는 최종 도착이 아니므로 안내를 끝내지 않는다. */
    private boolean arrived(Player player, NavDestination destination) {
        var location = player.getLocation();
        return player.getWorld().getName().equals(destination.world())
                && destination.distanceSquared(location.getX(), location.getY(), location.getZ()) <= arrivalRadius * arrivalRadius;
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
     *       (블록, 정수), {@code nav_distance_text}(단위를 붙인 거리 navigation.hud-distance, 거리가 없으면 빈 값), {@code nav_arrow}(시선 기준 8방향 화살표). 목적지가 다른 섬이면 이 섬에서 가장 가까운 교통
     *       정류장 기준이고 {@code nav_target}은 "다른 섬" 문구다. 정류장도 없으면 거리·화살표는 빈 값.</li>
     *   <li>목록: {@code nav_<분류>_count}, {@code nav_<분류>_<n>_id|name|sub|distance} (같은 섬, 가까운 순, 묶음은 한 줄)</li>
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
                return current == null || player == null ? "" : targetName(player, current);
            case "target_id":
                return current == null ? "" : current.id();
            case "distance":
                return current == null || player == null ? "" : distanceText(player, target(player, current));
            case "distance_text": {
                var distance = current == null || player == null ? "" : distanceText(player, target(player, current));
                return distance.isEmpty() ? "" : PlainTextComponentSerializer.plainText()
                        .serialize(messages.get("navigation.hud-distance", "distance", distance));
            }
            case "arrow":
                if (current == null || player == null) {
                    return "";
                }
                var point = target(player, current).point();
                if (point.isEmpty()) {
                    return "";
                }
                var location = player.getLocation();
                return NavDestinations.arrow(point.get().x() - location.getX(), point.get().z() - location.getZ(),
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
        var list = destinations.nearby(category.get(), islands, player.getWorld().getName(), location.getX(),
                location.getY(), location.getZ());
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
        var row = list.get(index - 1);
        return switch (parts[2]) {
            case "id" -> row.id();
            case "name" -> row.name();
            case "sub" -> row.sub();
            case "distance" -> distanceText(player, target(player, row.destination()));
            default -> null;
        };
    }

    private NavGuide.Target target(Player player, NavDestination destination) {
        var location = player.getLocation();
        return NavGuide.target(islands.same(player.getWorld().getName(), location.getX(), destination.world(), destination.x()),
                destination, () -> stations.apply(location));
    }

    /** HUD 목적지 이름. 다른 섬이면 "다른 섬" 문구에 정류장(없으면 목적지) 이름을 넣는다. */
    private String targetName(Player player, NavDestination destination) {
        var target = target(player, destination);
        if (target.kind() == NavGuide.Kind.DESTINATION) {
            return destination.name();
        }
        var name = target.point().map(NavGuide.Waypoint::name).orElse(destination.name());
        return PlainTextComponentSerializer.plainText().serialize(messages.get("navigation.hud-other-world", "name", name));
    }

    /** 안내 지점까지의 거리(블록, 천 단위 쉼표). 가리킬 곳이 없으면 빈 값. */
    private static String distanceText(Player player, NavGuide.Target target) {
        if (target.point().isEmpty()) {
            return "";
        }
        var location = player.getLocation();
        return kr.shkworld.shktown.core.common.Won.format(Math.round(Math.sqrt(target.point().get().distanceSquared(location.getX(), location.getY(),
                location.getZ()))));
    }

    private static String categories() {
        return String.join(", ", java.util.Arrays.stream(NavCategory.values()).map(NavCategory::id).toList());
    }
}
