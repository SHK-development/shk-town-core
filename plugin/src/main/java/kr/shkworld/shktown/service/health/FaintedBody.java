package kr.shkworld.shktown.service.health;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;
import org.bukkit.entity.Pose;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 기절한 사람의 몸 (vitals.md 6장): 쓰러진 자세로 보이고 걷거나 뛰지 못한다. 메인 스레드에서만 부른다.
 *
 * <p>서버가 정한 자세는 다른 사람에게만 보인다. 본인의 자세는 클라이언트가 공간을 보고 스스로 정하므로, 머리 위 한 칸이 막힌 것처럼 본인에게만
 * 보여 엎드리게 한다. 그 칸이 원래 막혀 있으면 그대로 둔다.
 */
final class FaintedBody {
    private static final float WALK_SPEED = 0.2f;
    /** 엎드린 몸의 높이보다 조금 높은 곳부터 막는다. */
    private static final double LYING_HEIGHT = 0.6;
    private static final BlockData CEILING = Material.BARRIER.createBlockData();

    private final NamespacedKey jump;
    /** 쓰러진 사람과 막힌 것처럼 보인 칸. */
    private final Map<UUID, Location> ceilings = new HashMap<>();

    FaintedBody(JavaPlugin plugin) {
        this.jump = new NamespacedKey(plugin, "faint_jump");
    }

    void lay(Player player) {
        player.setSprinting(false);
        player.setGliding(false);
        player.setFlying(false);
        // 걷는 속도는 플레이어 저장에 남는다. 기절 표시도 같은 저장에 남으므로 서버가 꺼졌다 켜져도 기절을 이어 가고, 깨어날 때 돌려놓는다
        player.setWalkSpeed(0);
        var strength = player.getAttribute(Attribute.JUMP_STRENGTH);
        if (strength != null && strength.getModifier(jump) == null) {
            strength.addTransientModifier(new AttributeModifier(jump, -1, AttributeModifier.Operation.MULTIPLY_SCALAR_1));
        }
        player.setPose(Pose.SWIMMING, true);
        ceilings.put(player.getUniqueId(), null);
        refresh(player);
    }

    /** 떨어지거나 옮겨진 자리에 맞춘다. */
    void refresh(Player player) {
        if (!ceilings.containsKey(player.getUniqueId())) {
            return;
        }
        var at = player.getLocation();
        at.setY(Math.ceil(at.getY() + LYING_HEIGHT));
        var ceiling = at.toBlockLocation();
        var previous = ceilings.get(player.getUniqueId());
        if (previous != null && !previous.equals(ceiling)) {
            restore(player, previous);
        }
        if (!ceiling.getBlock().isPassable()) {
            ceilings.put(player.getUniqueId(), null);
            return;
        }
        ceilings.put(player.getUniqueId(), ceiling);
        player.sendBlockChange(ceiling, CEILING);
    }

    /** 일으킨다. 쓰러뜨리지 않은 사람이면 아무것도 하지 않는다. */
    void raise(Player player) {
        if (!ceilings.containsKey(player.getUniqueId())) {
            return;
        }
        var ceiling = ceilings.remove(player.getUniqueId());
        if (ceiling != null) {
            restore(player, ceiling);
        }
        player.setWalkSpeed(WALK_SPEED);
        var strength = player.getAttribute(Attribute.JUMP_STRENGTH);
        if (strength != null) {
            strength.removeModifier(jump);
        }
        player.setPose(Pose.STANDING, false);
    }

    private static void restore(Player player, Location ceiling) {
        if (player.getWorld().equals(ceiling.getWorld())) {
            player.sendBlockChange(ceiling, ceiling.getBlock().getBlockData());
        }
    }
}
