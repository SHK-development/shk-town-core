package kr.shkworld.shktown.service.living;

import kr.shkworld.shktown.core.living.resource.ResourceNodeRules;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.entity.Entity;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * 운영진이 맵에 생산 노드(벌목·채광)를 세우고 치운다 ({@code /shkmap node}). 노드는 MythicMobs 몹이고 자리는 월드에 저장된다.
 * 캔 뒤 재생성을 기다리는 자리는 엔티티가 없으므로 치울 때 재생성 기록도 함께 지운다.
 */
public final class NodePlacement {
    private final Server server;
    private final Supplier<Collection<ResourceNodeRules>> rules;
    private final ResourceNodeRespawns respawns;

    public NodePlacement(Server server, Supplier<Collection<ResourceNodeRules>> rules, ResourceNodeRespawns respawns) {
        this.server = server;
        this.rules = rules;
        this.respawns = respawns;
    }

    /** 노드가 있는 직업 (woodcutting·mining). */
    public List<String> jobs() {
        return rules.get().stream().map(each -> each.license().getId()).sorted().toList();
    }

    /** 이 자리에 어떤 노드든 서 있거나 재생성을 기다리는가. */
    public boolean occupied(Location at) {
        return rules.get().stream().anyMatch(each -> present(at, each) || respawns.dueAt(at, each.tag()) != null);
    }

    /** 소환 명령을 보낸다. 명령 안에서 부르면 서버가 뒤로 미루므로 결과는 다음 틱 이후 {@link #placed}로 확인한다. */
    public void place(String job, Location at) {
        var rule = rule(job).orElseThrow();
        server.dispatchCommand(server.getConsoleSender(), "mm mobs spawn " + rule.mob() + " 1 " + "%s,%s,%s,%s".formatted(
                at.getWorld().getName(), at.getX(), at.getY(), at.getZ()));
    }

    public boolean placed(String job, Location at) {
        return rule(job).filter(each -> present(at, each)).isPresent();
    }

    /** 반경 안에서 가장 가까운 노드 하나를 치운다. @return 치운 노드의 직업과 자리 */
    public Optional<String> removeNearest(Location from, double radius) {
        var nearest = from.getWorld().getNearbyEntities(from, radius, radius, radius, entity -> owner(entity).isPresent())
                .stream().min(Comparator.comparingDouble(entity -> entity.getLocation().distanceSquared(from)));
        if (nearest.isPresent()) {
            var node = nearest.get();
            var job = owner(node).orElseThrow().license().getId();
            var at = node.getLocation();
            respawns.forget(at, 0.4);
            node.remove();
            return Optional.of(job + " " + at.getBlockX() + ", " + at.getBlockY() + ", " + at.getBlockZ());
        }
        return respawns.forget(from, radius);
    }

    private Optional<ResourceNodeRules> rule(String job) {
        return rules.get().stream().filter(each -> each.license().getId().equals(job)).findFirst();
    }

    private Optional<ResourceNodeRules> owner(Entity entity) {
        return rules.get().stream().filter(each -> entity.getScoreboardTags().contains(each.tag())).findFirst();
    }

    private static boolean present(Location at, ResourceNodeRules rule) {
        return !at.getWorld().getNearbyEntities(at, 0.4, 0.4, 0.4,
                entity -> entity.getScoreboardTags().contains(rule.tag())).isEmpty();
    }
}
