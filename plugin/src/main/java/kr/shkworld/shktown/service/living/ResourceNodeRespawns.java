package kr.shkworld.shktown.service.living;

import kr.shkworld.shktown.config.time.TimeSettings;
import kr.shkworld.shktown.core.living.resource.ResourceNodeRules;
import kr.shkworld.shktown.config.living.ResourceNodeRulesLoader;

import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class ResourceNodeRespawns {
    private final Server server;
    private final Logger logger;
    private final Path file;
    private final Map<UUID, Site> pending = new HashMap<>();
    private boolean dirty;

    public ResourceNodeRespawns(JavaPlugin plugin) throws IOException {
        server = plugin.getServer();
        logger = plugin.getLogger();
        file = plugin.getDataFolder().toPath().resolve("gathering-respawns.yml");
        if (Files.notExists(file)) {
            return;
        }
        var yaml = new YamlConfiguration();
        try {
            yaml.load(file.toFile());
            for (String key : yaml.getKeys(false)) {
                var row = yaml.getConfigurationSection(key);
                if (row == null || !row.isDouble("x") || !row.isDouble("y") || !row.isDouble("z")) {
                    throw new IOException("잘못된 자원 노드 재생성 위치: " + key);
                }
                pending.put(UUID.fromString(key), new Site(
                        UUID.fromString(row.getString("world", "")), row.getDouble("x"),
                        row.getDouble("y"), row.getDouble("z"), row.getLong("due"),
                        ResourceNodeRulesLoader.required(row, "mob"), ResourceNodeRulesLoader.required(row, "tag")
                ));
            }
        } catch (InvalidConfigurationException | IllegalArgumentException failure) {
            throw new IOException("자원 노드 재생성 기록을 읽을 수 없습니다.", failure);
        }
    }

    public void deplete(Entity node, ResourceNodeRules rules) {
        var location = node.getLocation();
        pending.put(node.getUniqueId(), new Site(location.getWorld().getUID(), location.getX(), location.getY(),
                location.getZ(), System.currentTimeMillis()
                + TimeSettings.millis(rules.license().getId(), rules.respawnMillis()), rules.mob(), rules.tag()));
        dirty = true;
        savePending();
        node.remove();
    }

    /** 이 자리에서 재생성을 기다리는 노드의 재생성 시각(밀리초). 기다리는 노드가 없으면 null. 엔티티가 바뀌어도 같은 자리면 같은 노드다. */
    public Long dueAt(Location at, String tag) {
        for (var site : pending.values()) {
            var location = site.location(server);
            if (location != null && site.tag().equals(tag) && location.getWorld().equals(at.getWorld())
                    && location.distanceSquared(at) < 0.16) {
                return site.due();
            }
        }
        return null;
    }

    /** 가장 가까운 재생성 대기 자리 하나를 잊는다 (운영진이 노드를 치울 때). @return 치운 자리 */
    public java.util.Optional<String> forget(Location from, double radius) {
        UUID nearest = null;
        double best = radius * radius;
        for (var entry : pending.entrySet()) {
            var at = entry.getValue().location(server);
            if (at != null && at.getWorld().equals(from.getWorld()) && at.distanceSquared(from) <= best) {
                nearest = entry.getKey();
                best = at.distanceSquared(from);
            }
        }
        if (nearest == null) {
            return java.util.Optional.empty();
        }
        var site = pending.remove(nearest);
        dirty = true;
        savePending();
        return java.util.Optional.of(site.mob() + " (재생성 대기) " + (int) Math.floor(site.x()) + ", "
                + (int) Math.floor(site.y()) + ", " + (int) Math.floor(site.z()));
    }

    public void tick() {
        long now = System.currentTimeMillis();
        var iterator = pending.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            var site = entry.getValue();
            var location = site.location(server);
            if (location == null || !location.isChunkLoaded()) {
                continue;
            }
            // 저장 직후 중단된 서버에 원래 엔티티가 남아 있으면 제거한다.
            var oldNode = server.getEntity(entry.getKey());
            if (oldNode != null && oldNode.getScoreboardTags().contains(site.tag())) {
                oldNode.remove();
            }
            if (now < site.due()) {
                continue;
            }
            var nodes = location.getWorld().getNearbyEntities(location, 0.4, 0.4, 0.4,
                    entity -> entity.getScoreboardTags().contains(site.tag()));
            if (nodes.isEmpty()) {
                String position = "%s,%s,%s,%s".formatted(location.getWorld().getName(),
                        location.getX(), location.getY(), location.getZ());
                server.dispatchCommand(server.getConsoleSender(), "mm mobs spawn " + site.mob() + " 1 " + position);
            } else {
                iterator.remove();
                dirty = true;
            }
        }
        savePending();
    }

    public void savePending() {
        if (!dirty) {
            return;
        }
        var yaml = new YamlConfiguration();
        pending.forEach((id, site) -> {
            var row = yaml.createSection(id.toString());
            row.set("world", site.world().toString());
            row.set("x", site.x());
            row.set("y", site.y());
            row.set("z", site.z());
            row.set("due", site.due());
            row.set("mob", site.mob());
            row.set("tag", site.tag());
        });
        try {
            var temp = file.resolveSibling("gathering-respawns.tmp");
            yaml.save(temp.toFile());
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            dirty = false;
        } catch (IOException failure) {
            logger.log(Level.WARNING, "자원 노드 재생성 기록을 저장하지 못했습니다.", failure);
        }
    }

    private record Site(UUID world, double x, double y, double z, long due, String mob, String tag) {
        Location location(Server server) {
            var loadedWorld = server.getWorld(world);
            return loadedWorld == null ? null : new Location(loadedWorld, x, y, z);
        }
    }
}
