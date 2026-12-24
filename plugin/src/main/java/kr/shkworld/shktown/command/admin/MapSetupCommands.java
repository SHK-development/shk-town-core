package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.config.location.Locations;
import kr.shkworld.shktown.core.living.farming.FarmingRules;
import kr.shkworld.shktown.core.location.Point;
import kr.shkworld.shktown.core.location.Zone;
import kr.shkworld.shktown.core.mapsetup.MapSnippets;
import kr.shkworld.shktown.core.mapsetup.MapSnippets.Block;
import kr.shkworld.shktown.core.mapsetup.MapSnippets.Spot;
import kr.shkworld.shktown.service.audit.AdminAudit;
import kr.shkworld.shktown.service.living.NodePlacement;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/**
 * {@code /shkmap}: 운영진이 맵에서 콘텐츠 위치를 정한다.
 * <ul>
 *   <li>{@code set}·{@code setblock}·{@code setzone}·{@code delete}: locations.yml의 지점·구역을 저장하고 바로 다시 읽는다
 *       (LOC-REQ-010). 그 ID를 쓰는 교통·내비·작업대·농사 구역·도축 우리 등이 재시작 없이 새 위치를 쓴다.</li>
 *   <li>{@code node}: 벌목·채광 노드를 세우고 치운다.</li>
 *   <li>{@code plots}: 농사 구역에 지어진 밭을 모두 찾아 farming.yml에 등록한다 ({@link PlotImport}).</li>
 *   <li>{@code list}·{@code tp}: 저장된 위치를 본다.</li>
 *   <li>나머지(S14): 파일을 바꾸지 않고 채팅·콘솔에 YAML 조각만 낸다 (farming.yml 밭, skinning.yml 새 우리 등).</li>
 * </ul>
 * 찍은 모서리는 메모리에만 있고 접속을 끊으면 사라진다.
 */
public final class MapSetupCommands implements CommandExecutor, TabCompleter, Listener {
    public static final String PERMISSION = "shktown.mapsetup";
    /** 저장한 위치를 다시 읽는 {@code /shktown reload}의 권한. */
    private static final String RELOAD_PERMISSION = "shktown.admin";
    private static final String AUDIT_LOCATION = "map.location";
    private static final String AUDIT_NODE = "map.node";
    private static final String AUDIT_PLOTS = "map.plots";
    private static final double NODE_REMOVE_RADIUS = 3;
    private static final int LIST_LIMIT = 30;
    private static final List<String> SUBCOMMANDS = List.of("set", "setblock", "setzone", "delete", "list", "tp", "node",
            "plots", "pos1", "pos2", "point", "zone", "plot", "spawn", "entry", "exit", "pen", "clear");
    /** 구역 kind 후보. 다른 kind도 직접 쓸 수 있다. */
    private static final List<String> ZONE_KINDS = List.of("fishing", "mining", "woodcutting", "farming", "slaughter",
            "cityhall", "train", "transit_safe");

    private record Marks(Block pos1, Block pos2, Block spawn, Spot entry, Spot exit, String world) {
        Marks with(Block p1, Block p2, Block sp, Spot en, Spot ex, String w) {
            return new Marks(p1 != null ? p1 : pos1, p2 != null ? p2 : pos2, sp != null ? sp : spawn,
                    en != null ? en : entry, ex != null ? ex : exit, w);
        }
    }

    private final JavaPlugin plugin;
    private final Locations locations;
    private final AdminAudit audit;
    /** 생활 콘텐츠가 꺼져 있으면 null을 준다. */
    private final Supplier<NodePlacement> nodes;
    private final PlotImport plots;
    private final Map<UUID, Marks> marks = new ConcurrentHashMap<>();

    public MapSetupCommands(JavaPlugin plugin, Locations locations, AdminAudit audit, Supplier<NodePlacement> nodes,
                            Supplier<FarmingRules> farming, Supplier<CompletableFuture<Map<String, UUID>>> farmOwners) {
        this.plugin = plugin;
        this.locations = locations;
        this.audit = audit;
        this.nodes = nodes;
        this.plots = new PlotImport(plugin, farming, locations::refs, farmOwners, audit);
    }

    public void enable() {
        var command = Objects.requireNonNull(plugin.getCommand("shkmap"));
        command.setExecutor(this);
        command.setTabCompleter(this);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        marks.remove(event.getPlayer().getUniqueId());
        plots.forget(event.getPlayer().getUniqueId());
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("게임 안에서만 사용할 수 있습니다.");
            return true;
        }
        if (!player.hasPermission(PERMISSION)) {
            player.sendMessage("권한이 없습니다.");
            return true;
        }
        if (args.length == 0) {
            return false;
        }
        var id = player.getUniqueId();
        var current = marks.getOrDefault(id, new Marks(null, null, null, null, null, null));
        var world = player.getWorld().getName();
        if (current.world() != null && !current.world().equals(world)) {
            // 다른 월드의 좌표가 섞여 하나의 설정 조각이 되는 것을 막는다.
            current = new Marks(null, null, null, null, null, null);
        }
        var sub = args[0].toLowerCase();
        switch (sub) {
            case "set" -> {
                var here = player.getLocation();
                savePoint(player, args, here.getX(), here.getY(), here.getZ(), here.getYaw(), here.getPitch());
            }
            case "setblock" -> {
                var block = target(player);
                savePoint(player, args, block.x(), block.y(), block.z(), 0, 0);
            }
            case "setzone" -> saveZone(player, args, current);
            case "delete" -> delete(player, args);
            case "list" -> list(player, args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "");
            case "tp" -> teleport(player, args);
            case "node" -> node(player, args);
            case "plots" -> plots(player, args);
            case "pos1", "pos2" -> {
                var block = target(player);
                marks.put(id, sub.equals("pos1") ? current.with(block, null, null, null, null, world)
                        : current.with(null, block, null, null, null, world));
                player.sendMessage(sub + " = " + block.x() + ", " + block.y() + ", " + block.z() + " (바라보는 블록)");
            }
            case "spawn" -> {
                var block = target(player);
                // 동물은 바라본 블록 바로 위에 생성한다.
                var above = new Block(block.x(), block.y() + 1, block.z());
                marks.put(id, current.with(null, null, above, null, null, world));
                player.sendMessage("spawn = " + above.x() + ", " + above.y() + ", " + above.z());
            }
            case "entry", "exit" -> {
                var spot = spot(player.getLocation());
                marks.put(id, sub.equals("entry") ? current.with(null, null, null, spot, null, world)
                        : current.with(null, null, null, null, spot, world));
                player.sendMessage(sub + " = " + spot.x() + ", " + spot.y() + ", " + spot.z() + ", " + spot.yaw()
                        + " (서 있는 위치·방향)");
            }
            case "point" -> {
                if (args.length != 2 || !MapSnippets.validLocationId(args[1])) {
                    player.sendMessage("/shkmap point <ID>  (ID는 소문자·숫자·_·- 1~48자, 서 있는 위치·방향을 locations.yml 지점으로 냅니다)");
                    return true;
                }
                var here = player.getLocation();
                emit(player, MapSnippets.locationPoint(args[1], locations.registry().logicalWorld(world), here.getX(),
                        here.getY(), here.getZ(), here.getYaw(), here.getPitch()));
            }
            case "zone" -> {
                if (args.length == 3) {
                    zoneForLocations(player, args[1], args[2], current, world);
                    return true;
                }
                if (args.length != 1 || current.pos1() == null || current.pos2() == null) {
                    player.sendMessage("먼저 /shkmap pos1, pos2로 두 모서리를 찍으세요 (아래·위 모서리).");
                    return true;
                }
                emit(player, MapSnippets.zone(world, current.pos1(), current.pos2()));
            }
            case "plot" -> {
                if (args.length != 2 || !MapSnippets.validId(args[1]) || current.pos1() == null) {
                    player.sendMessage("/shkmap pos1 로 밭의 북서쪽(최소 x·z) 모서리 경작지 블록을 찍고 /shkmap plot <ID> 를 입력하세요.");
                    return true;
                }
                emit(player, MapSnippets.plot(args[1], current.pos1()));
            }
            case "pen" -> {
                if (args.length < 3 || args.length > 4 || !MapSnippets.validId(args[1])
                        || !MapSnippets.validAnimal(args[2])) {
                    player.sendMessage("/shkmap pen <ID> <chicken|pig|cow> [spread]  (먼저 spawn·entry·exit를 찍으세요)");
                    return true;
                }
                if (current.spawn() == null || current.entry() == null || current.exit() == null) {
                    player.sendMessage("spawn, entry, exit를 모두 찍어야 합니다.");
                    return true;
                }
                int spread;
                try {
                    spread = args.length == 4 ? Integer.parseInt(args[3]) : 3;
                } catch (NumberFormatException e) {
                    player.sendMessage("spread는 0~16 정수여야 합니다.");
                    return true;
                }
                if (spread < 0 || spread > 16) {
                    player.sendMessage("spread는 0~16 정수여야 합니다.");
                    return true;
                }
                emit(player, MapSnippets.pen(args[1], args[2], world, current.spawn(), spread, current.entry(),
                        current.exit()));
            }
            case "clear" -> {
                marks.remove(id);
                player.sendMessage("찍은 위치를 모두 지웠습니다.");
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    /** {@code /shkmap set|setblock <ID> <사유...>}. */
    private void savePoint(Player player, String[] args, double x, double y, double z, float yaw, float pitch) {
        if (args.length < 2 || !MapSnippets.validLocationId(args[1])) {
            player.sendMessage("/shkmap set <ID> <사유...> (서 있는 자리) 또는 /shkmap setblock <ID> <사유...> (바라보는 블록)");
            player.sendMessage("ID는 소문자·숫자·_·- 1~48자입니다. 저장된 ID는 /shkmap list로 봅니다.");
            return;
        }
        var id = args[1];
        if (locations.registry().zone(id).isPresent()) {
            player.sendMessage(id + " ID는 이미 구역으로 등록돼 있습니다. /shkmap setzone을 쓰거나 다른 ID를 쓰세요.");
            return;
        }
        var request = editRequest(player, args, 2);
        if (request == null) {
            return;
        }
        var old = locations.registry().point(id);
        var world = player.getWorld().getName();
        save(player, request, "points", id, world, logical -> MapSnippets.pointEntry(logical, x, y, z, yaw, pitch,
                old.map(Point::npcId).orElse(null), old.map(Point::note).orElse("")), old.map(MapSetupCommands::text).orElse(null),
                world + " " + coordinates(x, y, z));
        old.map(Point::npcId).ifPresent(npc -> player.sendMessage("이 지점은 NPC " + npc + "번과 짝입니다. NPC도 옮기려면: /npc select "
                + npc + " 다음 /npc tphere"));
    }

    /** {@code /shkmap setzone <ID> <kind> <사유...>}: pos1·pos2를 구역으로 저장한다. */
    private void saveZone(Player player, String[] args, Marks current) {
        if (args.length < 3 || !MapSnippets.validLocationId(args[1]) || !MapSnippets.validKind(args[2])) {
            player.sendMessage("/shkmap setzone <ID> <kind> <사유...>  (먼저 pos1·pos2로 두 모서리를 찍으세요. kind: "
                    + String.join("·", ZONE_KINDS) + " 등)");
            return;
        }
        if (current.pos1() == null || current.pos2() == null) {
            player.sendMessage("먼저 /shkmap pos1, pos2로 두 모서리를 찍으세요 (아래·위 모서리).");
            return;
        }
        var id = args[1];
        if (locations.registry().point(id).isPresent()) {
            player.sendMessage(id + " ID는 이미 지점으로 등록돼 있습니다. /shkmap set을 쓰거나 다른 ID를 쓰세요.");
            return;
        }
        var request = editRequest(player, args, 3);
        if (request == null) {
            return;
        }
        var old = locations.registry().zone(id);
        var a = current.pos1();
        var b = current.pos2();
        save(player, request, "zones", id, current.world(), logical -> MapSnippets.zoneEntry(args[2], logical, a, b,
                old.map(Zone::note).orElse("")), old.map(MapSetupCommands::text).orElse(null),
                current.world() + " " + coordinates(a.x(), a.y(), a.z()) + " ~ " + coordinates(b.x(), b.y(), b.z()));
    }

    private void delete(Player player, String[] args) {
        var registry = locations.registry();
        var id = args.length < 2 ? "" : args[1];
        var point = registry.point(id);
        var zone = registry.zone(id);
        if (point.isEmpty() && zone.isEmpty()) {
            player.sendMessage("/shkmap delete <ID> <사유...>  (저장된 ID는 /shkmap list로 봅니다)");
            return;
        }
        var users = locations.namedBy(id);
        if (!users.isEmpty()) {
            player.sendMessage(id + " 자리를 쓰는 설정이 있어 지우지 않았습니다: " + String.join(", ", users));
            return;
        }
        var request = editRequest(player, args, 2);
        if (request != null) {
            save(player, request, point.isPresent() ? "points" : "zones", id, null, null,
                    point.map(MapSetupCommands::text).orElseGet(() -> text(zone.orElseThrow())), null);
        }
    }

    /** 저장하고 바로 다시 읽게 하는 명령이므로 다시 읽을 권한도 있어야 한다. 안 되면 이유를 알리고 null. */
    private AdminAudit.Request editRequest(Player player, String[] args, int from) {
        if (!player.hasPermission(RELOAD_PERMISSION)) {
            player.sendMessage("위치를 저장하려면 " + RELOAD_PERMISSION + " 권한도 필요합니다.");
            return null;
        }
        return audit.request(player, AUDIT_LOCATION, args, from);
    }

    private void save(Player player, AdminAudit.Request request, String section, String id, String world,
                      UnaryOperator<String> entry, String before, String after) {
        try {
            locations.save(section, id, world, entry);
        } catch (IOException error) {
            plugin.getLogger().warning("[shkmap] " + error.getMessage());
            player.sendMessage("저장하지 못했습니다. " + error.getMessage());
            return;
        }
        audit.recordAsync(request.done(null, "locations.yml " + section + "." + id,
                entry == null ? "위치 삭제" : "위치 저장", before, after));
        player.sendMessage(entry == null ? id + " 자리를 지웠습니다." : id + " = " + after + " 저장했습니다.");
        if (entry != null) {
            var users = locations.usedBy(id);
            player.sendMessage(users.isEmpty()
                    ? "아직 이 ID를 쓰는 설정이 없습니다. transit.yml·navigation.yml·workbench.yml 등에 ref: " + id
                    + " 를 적고 /shktown reload로 다시 읽으세요."
                    : "이 위치를 쓰는 설정: " + String.join(", ", users));
        }
        plugin.getServer().dispatchCommand(player, "shktown reload locations " + request.reason());
    }

    private void list(Player player, String prefix) {
        var registry = locations.registry();
        var lines = Stream.concat(
                registry.points().stream().filter(point -> point.id().startsWith(prefix))
                        .map(point -> point.id() + " - 지점 " + text(point)),
                registry.zones().stream().filter(zone -> zone.id().startsWith(prefix))
                        .map(zone -> zone.id() + " - 구역 " + text(zone))).toList();
        if (lines.isEmpty()) {
            player.sendMessage("저장된 위치가 없습니다" + (prefix.isEmpty() ? "." : ": " + prefix));
            return;
        }
        lines.stream().limit(LIST_LIMIT).forEach(player::sendMessage);
        if (lines.size() > LIST_LIMIT) {
            player.sendMessage("그 밖에 " + (lines.size() - LIST_LIMIT) + "개. /shkmap list <앞글자>로 줄여 보세요.");
        }
    }

    private void teleport(Player player, String[] args) {
        var id = args.length < 2 ? "" : args[1];
        var registry = locations.registry();
        var target = registry.point(id).map(point -> new Location(plugin.getServer().getWorld(point.world()), point.x(),
                point.y(), point.z(), point.yaw(), point.pitch())).or(() -> registry.zone(id).map(zone ->
                new Location(plugin.getServer().getWorld(zone.world()), (zone.minX() + zone.maxX() + 1) / 2.0, zone.minY(),
                        (zone.minZ() + zone.maxZ() + 1) / 2.0)));
        if (target.isEmpty() || target.get().getWorld() == null) {
            player.sendMessage("/shkmap tp <ID>  (저장된 ID는 /shkmap list로 봅니다)");
            return;
        }
        player.teleportAsync(target.get());
    }

    /** {@code /shkmap plots}: 지어진 밭 찾기. {@code /shkmap plots 등록 <사유...>}: 찾은 밭을 저장하고 바로 적용. */
    private void plots(Player player, String[] args) {
        if (args.length == 1) {
            plots.preview(player);
            return;
        }
        if (!args[1].equals(PlotImport.CONFIRM)) {
            player.sendMessage("/shkmap plots (찾기만 함) 다음 /shkmap plots " + PlotImport.CONFIRM + " <사유...>");
            return;
        }
        if (!player.hasPermission(RELOAD_PERMISSION)) {
            player.sendMessage("밭을 저장하려면 " + RELOAD_PERMISSION + " 권한도 필요합니다.");
            return;
        }
        var request = audit.request(player, AUDIT_PLOTS, args, 2);
        if (request != null) {
            plots.confirm(player, request, () -> plugin.getServer().dispatchCommand(player,
                    "shktown reload farming " + request.reason()));
        }
    }

    /** {@code /shkmap node <직업> <사유...>}·{@code /shkmap node remove <사유...>}. */
    private void node(Player player, String[] args) {
        var placement = nodes.get();
        if (placement == null) {
            player.sendMessage("생활 콘텐츠가 꺼져 있어 노드를 다룰 수 없습니다.");
            return;
        }
        var action = args.length < 2 ? "" : args[1].toLowerCase(Locale.ROOT);
        if (!action.equals("remove") && !placement.jobs().contains(action)) {
            player.sendMessage("/shkmap node <" + String.join("|", placement.jobs()) + "> <사유...>  (바라보는 블록 위에 세웁니다)");
            player.sendMessage("/shkmap node remove <사유...>  (" + (int) NODE_REMOVE_RADIUS + "블록 안에서 가장 가까운 노드를 치웁니다)");
            return;
        }
        var request = audit.request(player, AUDIT_NODE, args, 2);
        if (request == null) {
            return;
        }
        if (action.equals("remove")) {
            var removed = placement.removeNearest(player.getLocation(), NODE_REMOVE_RADIUS);
            removed.ifPresent(node -> audit.recordAsync(request.done(null, "생산 노드", "노드 철거", node, null)));
            player.sendMessage(removed.map(node -> "노드를 치웠습니다: " + node).orElse("가까운 곳에 노드가 없습니다."));
            return;
        }
        var block = target(player);
        var at = new Location(player.getWorld(), block.x() + 0.5, block.y() + 1, block.z() + 0.5);
        if (placement.occupied(at)) {
            player.sendMessage("이 자리에는 이미 노드가 있거나 재생성을 기다리고 있습니다.");
            return;
        }
        placement.place(action, at);
        // 소환은 명령이 끝난 뒤 실행된다. 실제로 섰는지 확인하고 알린다.
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            var where = coordinates(at.getX(), at.getY(), at.getZ());
            if (placement.placed(action, at)) {
                audit.recordAsync(request.done(null, "생산 노드", "노드 설치", null,
                        action + " " + at.getWorld().getName() + " " + where));
                player.sendMessage("노드를 세웠습니다: " + action + " " + where);
            } else {
                player.sendMessage("노드를 세우지 못했습니다. MythicMobs 콘솔 로그를 확인하세요.");
            }
        }, 5);
    }

    private static String text(Point point) {
        return point.world() + " " + coordinates(point.x(), point.y(), point.z())
                + (point.npcId() == null ? "" : " (NPC " + point.npcId() + ")");
    }

    private static String text(Zone zone) {
        return zone.kind() + " " + zone.world() + " " + coordinates(zone.minX(), zone.minY(), zone.minZ()) + " ~ "
                + coordinates(zone.maxX(), zone.maxY(), zone.maxZ());
    }

    private static String coordinates(double x, double y, double z) {
        return String.format(Locale.ROOT, "%.1f, %.1f, %.1f", x, y, z).replace(".0", "");
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission(PERMISSION)) {
            return List.of();
        }
        if (args.length == 1) {
            return startingWith(SUBCOMMANDS.stream(), args[0]);
        }
        var registry = locations.registry();
        var points = registry.points().stream().map(Point::id);
        var zones = registry.zones().stream().map(Zone::id);
        return switch (args[0].toLowerCase(Locale.ROOT)) {
            case "set", "setblock" -> args.length == 2 ? startingWith(points, args[1])
                    : audit.completeReason(AUDIT_LOCATION, args, 2);
            case "setzone" -> args.length == 2 ? startingWith(zones, args[1])
                    : args.length == 3 ? startingWith(ZONE_KINDS.stream(), args[2])
                    : audit.completeReason(AUDIT_LOCATION, args, 3);
            case "delete" -> args.length == 2 ? startingWith(Stream.concat(points, zones), args[1])
                    : audit.completeReason(AUDIT_LOCATION, args, 2);
            case "list", "tp" -> args.length == 2 ? startingWith(Stream.concat(points, zones), args[1]) : List.of();
            case "node" -> {
                var placement = nodes.get();
                yield args.length > 2 ? audit.completeReason(AUDIT_NODE, args, 2)
                        : startingWith(Stream.concat(placement == null ? Stream.of() : placement.jobs().stream(),
                        Stream.of("remove")), args[1]);
            }
            case "plots" -> args.length == 2 ? startingWith(Stream.of(PlotImport.CONFIRM), args[1])
                    : audit.completeReason(AUDIT_PLOTS, args, 2);
            case "zone" -> args.length == 3 ? startingWith(ZONE_KINDS.stream(), args[2]) : List.of();
            case "pen" -> args.length == 3 ? startingWith(Stream.of("chicken", "pig", "cow"), args[2]) : List.of();
            default -> List.of();
        };
    }

    private static List<String> startingWith(Stream<String> candidates, String typed) {
        var prefix = typed.toLowerCase(Locale.ROOT);
        return candidates.filter(each -> each.startsWith(prefix)).toList();
    }

    /** {@code /shkmap zone <id> <kind>}: pos1·pos2를 locations.yml 구역으로 낸다. */
    private void zoneForLocations(Player player, String id, String kind, Marks current, String world) {
        if (!MapSnippets.validLocationId(id) || !MapSnippets.validKind(kind)) {
            player.sendMessage("/shkmap zone <ID> <kind>  (ID는 소문자·숫자·_·- 1~48자, kind는 소문자 단어: fishing·mining·woodcutting·farming·slaughter·cityhall 등)");
            return;
        }
        if (current.pos1() == null || current.pos2() == null) {
            player.sendMessage("먼저 /shkmap pos1, pos2로 두 모서리를 찍으세요 (아래·위 모서리).");
            return;
        }
        emit(player, MapSnippets.locationZone(id, kind, locations.registry().logicalWorld(world), current.pos1(),
                current.pos2()));
    }

    private static Block target(Player player) {
        var block = player.getTargetBlockExact(8);
        if (block != null) {
            return new Block(block.getX(), block.getY(), block.getZ());
        }
        var loc = player.getLocation();
        return new Block(loc.getBlockX(), loc.getBlockY() - 1, loc.getBlockZ());
    }

    private static Spot spot(Location loc) {
        return new Spot(loc.getBlockX(), loc.getBlockY(), loc.getBlockZ(), Math.round(loc.getYaw()));
    }

    private void emit(Player player, String snippet) {
        player.sendMessage("설정에 붙여 넣을 조각 (콘솔에도 출력):");
        for (var line : snippet.split("\n")) {
            player.sendMessage(line);
        }
        plugin.getLogger().info("[shkmap] " + player.getName() + " 요청:\n" + snippet);
        var shared = locations.registry().logicalWorlds(player.getWorld().getName());
        if (shared.size() > 1) {
            // 섬을 나누기 전(한 월드에 1섬·2섬): 나중에 worlds만 바꾸면 되도록 장소가 속한 섬 이름을 적게 한다.
            player.sendMessage("이 월드는 " + String.join("·", shared) + "가 함께 씁니다. 2섬 장소면 world를 island2로 고쳐 붙이세요.");
        }
    }
}
