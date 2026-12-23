package kr.shkworld.shktown.service.health;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import kr.shkworld.shktown.core.health.BloodRules;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.entity.Player;

/** 다친 사람의 몸통에서 붉은 조각이 튄다. 다친 사람을 볼 수 있는 가까운 사람에게만 보인다. 메인 스레드에서만 부른다. */
final class BloodEffects {
    /** 조각이 퍼지는 폭과 튀는 속도 (블록). */
    private static final double SPREAD = 0.2;
    private static final double SPEED = 0.1;

    private final Map<UUID, Integer> lastTick = new HashMap<>();

    void splash(Player player, BloodRules rules, String cause, double damage) {
        int count = rules.count(cause, damage);
        int now = player.getServer().getCurrentTick();
        var last = lastTick.get(player.getUniqueId());
        if (count == 0 || last != null && now - last < rules.intervalTicks()) {
            return;
        }
        lastTick.put(player.getUniqueId(), now);
        var at = player.getLocation().add(0, player.getHeight() * 0.6, 0);
        player.getWorld().spawnParticle(Particle.BLOCK, player.getWorld().getPlayers(), player, at.getX(), at.getY(), at.getZ(),
                count, SPREAD, SPREAD, SPREAD, SPEED, Material.REDSTONE_BLOCK.createBlockData(), false);
    }

    void forget(UUID player) {
        lastTick.remove(player);
    }
}
