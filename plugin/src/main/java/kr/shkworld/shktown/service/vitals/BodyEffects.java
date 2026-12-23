package kr.shkworld.shktown.service.vitals;

import io.papermc.paper.event.entity.EntityKnockbackEvent;
import io.papermc.paper.event.entity.EntityPushedByEntityAttackEvent;
import kr.shkworld.shktown.core.vitals.BuffEffect;
import kr.shkworld.shktown.core.vitals.BuffLookup;
import kr.shkworld.shktown.core.vitals.MoveMath;
import org.bukkit.GameMode;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.attribute.AttributeModifier.Operation;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 몸의 움직임을 바꾸는 장비 효과 (enchant-mod.md 5절): 수영, 잠수, 호흡, 등반, 웅크리기, 후진, 손에 든 장비의 이동속도, 밀치기.
 *
 * <p>값은 속성 수정치로 넣는다. 지금 동작에 맞는 값을 2틱마다 다시 계산하므로 동작이 끝나면 저절로 걷히고, 저장되지 않는 수정치라 접속을
 * 끊거나 서버가 꺼져도 남지 않는다.
 */
public final class BodyEffects implements Listener {
    private static final int PERIOD = 2;

    private final JavaPlugin plugin;
    private final BuffLookup buffs;
    private final NamespacedKey sneak;
    private final NamespacedKey breath;
    private final NamespacedKey back;
    private final NamespacedKey held;
    private final NamespacedKey water;
    private final NamespacedKey climb;

    public BodyEffects(JavaPlugin plugin, BuffLookup buffs) {
        this.plugin = plugin;
        this.buffs = buffs;
        this.sneak = new NamespacedKey(plugin, "buff_sneak");
        this.breath = new NamespacedKey(plugin, "buff_breath");
        this.back = new NamespacedKey(plugin, "buff_back");
        this.held = new NamespacedKey(plugin, "buff_held");
        this.water = new NamespacedKey(plugin, "buff_water");
        this.climb = new NamespacedKey(plugin, "buff_climb");
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getScheduler().runTaskTimer(plugin, () -> plugin.getServer().getOnlinePlayers().forEach(this::sync), PERIOD, PERIOD);
    }

    private void sync(Player player) {
        set(player, Attribute.SNEAKING_SPEED, sneak, total(player, BuffEffect.SNEAK_SPEED) / 100, Operation.ADD_SCALAR);
        set(player, Attribute.OXYGEN_BONUS, breath, Math.max(0, total(player, BuffEffect.BREATH)) / 100, Operation.ADD_NUMBER);
        set(player, Attribute.MOVEMENT_SPEED, held, total(player, BuffEffect.HELD_SPEED) / 100, Operation.MULTIPLY_SCALAR_1);
        moving(player, player.getGameMode() != GameMode.SPECTATOR && !player.isInsideVehicle() && !player.isFlying());
    }

    /** 동작하는 동안에만 붙는 것. */
    private void moving(Player player, boolean active) {
        var input = player.getCurrentInput();
        set(player, Attribute.MOVEMENT_SPEED, back, active && input.isBackward() && !input.isForward()
                ? total(player, BuffEffect.BACK_SPEED) / 100 : 0, Operation.MULTIPLY_SCALAR_1);
        set(player, Attribute.GRAVITY, climb, active && player.isClimbing()
                ? MoveMath.climbGravity(total(player, BuffEffect.CLIMB_SPEED)) : 0, Operation.ADD_NUMBER);
        double percent = !active || !player.isInWater() ? 0
                : total(player, player.isUnderWater() ? BuffEffect.DIVE_SPEED : BuffEffect.SWIM_SPEED);
        set(player, Attribute.WATER_MOVEMENT_EFFICIENCY, water, percent == 0 ? 0 : MoveMath.waterEfficiency(percent, player.isSprinting(),
                player.isOnGround(), player.getAttribute(Attribute.MOVEMENT_SPEED).getValue()), Operation.ADD_NUMBER);
    }

    private double total(Player player, BuffEffect effect) {
        return buffs.total(player.getUniqueId(), effect);
    }

    private static void set(Player player, Attribute attribute, NamespacedKey key, double amount, Operation operation) {
        var instance = player.getAttribute(attribute);
        if (instance == null) {
            return;
        }
        var current = instance.getModifier(key);
        if (current != null) {
            if (Math.abs(current.getAmount() - amount) < 1e-9) {
                return;
            }
            instance.removeModifier(key);
        }
        if (amount != 0) {
            instance.addTransientModifier(new AttributeModifier(key, amount, operation));
        }
    }

    /** 사다리나 물에서 순간이동하면 도착한 곳에서 바로 원래 값으로 움직인다. */
    @EventHandler(ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        moving(event.getPlayer(), false);
    }

    /** 근접 공격이 상대를 밀치는 거리. */
    @EventHandler(ignoreCancelled = true)
    public void onKnockback(EntityPushedByEntityAttackEvent event) {
        if (event.getPushedBy() instanceof Player player && (event.getCause() == EntityKnockbackEvent.Cause.ENTITY_ATTACK)) {
            double percent = total(player, BuffEffect.KNOCKBACK);
            if (percent != 0) {
                var push = event.getKnockback();
                double scale = Math.max(0, 1 + percent / 100);
                event.setKnockback(push.setX(push.getX() * scale).setZ(push.getZ() * scale));
            }
        }
    }
}
