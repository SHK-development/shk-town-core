package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.config.location.Locations;
import kr.shkworld.shktown.core.mapsetup.MapSnippets;
import kr.shkworld.shktown.core.mapsetup.MapSnippets.Block;
import kr.shkworld.shktown.core.mapsetup.MapSnippets.Spot;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@code /shkmap} (S14): 맵이 확정되면 운영진이 좌표를 찍어 농사 구역·밭·도축 우리 설정 조각을 얻는다. 읽기 전용이다:
 * 설정 파일과 월드를 바꾸지 않고 채팅·콘솔에 YAML 조각만 출력한다 (farming.yml·skinning.yml에 직접 붙여 넣는다).
 * 찍은 위치는 메모리에만 있고 접속을 끊으면 사라진다.
 *
 * <p>{@code /shkmap point <id>}·{@code /shkmap zone <id> <kind>}는 locations.yml(위치 레지스트리)에 붙여 넣을 조각을 낸다
 * (LOC-REQ-008). 월드는 레지스트리의 논리 월드 이름으로 낸다.
 */
public final class MapSetupCommands implements CommandExecutor, Listener {
    public static final String PERMISSION = "shktown.mapsetup";

    private record Marks(Block pos1, Block pos2, Block spawn, Spot entry, Spot exit, String world) {
        Marks with(Block p1, Block p2, Block sp, Spot en, Spot ex, String w) {
            return new Marks(p1 != null ? p1 : pos1, p2 != null ? p2 : pos2, sp != null ? sp : spawn,
                    en != null ? en : entry, ex != null ? ex : exit, w);
        }
    }

    private final JavaPlugin plugin;
    private final Locations locations;
    private final Map<UUID, Marks> marks = new ConcurrentHashMap<>();

    public MapSetupCommands(JavaPlugin plugin, Locations locations) {
        this.plugin = plugin;
        this.locations = locations;
    }

    public void enable() {
        Objects.requireNonNull(plugin.getCommand("shkmap")).setExecutor(this);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        marks.remove(event.getPlayer().getUniqueId());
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
