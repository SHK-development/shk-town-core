package kr.shkworld.shktown.service.living;

import org.bukkit.Difficulty;
import org.bukkit.GameMode;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;

/**
 * 평화로움 난이도에서 도축 동물이 반격하게 한다 (SLAUGHTER-RISK-006). 평화로움에서는 몹이 플레이어를 표적으로 삼지 못하고 피해
 * 이벤트도 생기지 않아, 맞은 동물이 주인을 쫓아가 때리는 일을 여기서 대신한다. 다른 난이도에서는 아무것도 하지 않는다.
 *
 * <p>거리·간격은 바닐라 근접 공격과 같다. 피해는 호출자가 가상 체력으로 처리한다. 메인 스레드에서만 부른다.
 */
final class PeacefulRetaliation {
    /** 바닐라 근접 공격이 닿는 범위: 몹의 상자를 옆으로 이만큼 넓혀 상대와 겹치는지 본다. */
    private static final double REACH = 0.83;
    /** 한 마리가 다시 때리기까지의 틱. */
    private static final int ATTACK_TICKS = 20;
    /** 여러 마리가 함께 때려도 플레이어가 다시 맞기까지의 틱 (바닐라 피격 무적). */
    private static final int HURT_TICKS = 10;
    private static final double KNOCKBACK = 0.4;

    private final JavaPlugin plugin;
    /** 맞은 동물 → 다음에 때릴 수 있는 틱. 한 번도 맞지 않은 동물은 없다. */
    private final Map<UUID, Integer> angry = new HashMap<>();
    private int nextHurt;

    PeacefulRetaliation(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    /** 주인이 동물을 때렸다. */
    void provoked(Entity animal) {
        if (peaceful(animal)) {
            angry.putIfAbsent(animal.getUniqueId(), 0);
        }
    }

    /**
     * 화난 동물이 주인을 쫓고, 닿으면 때린다. 몇 틱마다 부른다.
     *
     * @param hit 때린 순간 (맞은 사람, 때린 동물)
     */
    void tick(Player owner, BiConsumer<Player, Entity> hit) {
        if (angry.isEmpty() || owner.getGameMode() == GameMode.CREATIVE || owner.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        int now = plugin.getServer().getCurrentTick();
        angry.keySet().removeIf(id -> !(plugin.getServer().getEntity(id) instanceof Mob mob) || !mob.isValid());
        for (var entry : angry.entrySet()) {
            if (!(plugin.getServer().getEntity(entry.getKey()) instanceof Mob mob) || !peaceful(mob)
                    || !mob.getWorld().equals(owner.getWorld())) {
                continue;
            }
            mob.getPathfinder().moveTo(owner);
            mob.lookAt(owner);
            boolean reaches = mob.getBoundingBox().expand(REACH, 0, REACH).overlaps(owner.getBoundingBox())
                    && mob.hasLineOfSight(owner);
            if (!reaches || now < entry.getValue() || now < nextHurt) {
                continue;
            }
            entry.setValue(now + ATTACK_TICKS);
            nextHurt = now + HURT_TICKS;
            strike(mob, owner);
            hit.accept(owner, mob);
            return; // 즉사면 세션이 끝나 이 목록도 쓰지 않는다. 다음 동물은 피격 무적이 끝난 뒤에 때린다
        }
    }

    /** 바닐라에서 맞았을 때와 같은 연출. */
    private static void strike(Mob mob, Player owner) {
        mob.swingMainHand();
        owner.playHurtAnimation(0);
        owner.getWorld().playSound(owner.getLocation(), Sound.ENTITY_PLAYER_HURT, SoundCategory.PLAYERS, 1f, 1f);
        var from = mob.getLocation();
        var to = owner.getLocation();
        owner.knockback(KNOCKBACK, from.getX() - to.getX(), from.getZ() - to.getZ());
    }

    private static boolean peaceful(Entity entity) {
        return entity.getWorld().getDifficulty() == Difficulty.PEACEFUL;
    }
}
