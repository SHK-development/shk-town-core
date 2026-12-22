package kr.shkworld.shktown.service.medical;

import kr.shkworld.shktown.core.medical.UniformSpeed;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * 119 근무복 이동속도 (MEDICAL 기획서 다.⑤): 접속자마다 매초 갑옷 칸 4개에서 근무복 부위 수를 세어 이동속도 수정치를 맞춘다.
 * 저장되지 않는 수정치라 접속 종료·서버 종료 뒤 남지 않고, 리스폰·월드 이동으로 지워져도 다음 초에 다시 붙는다.
 * 퇴근하면 근무복이 사라지므로(MEDICAL-REQ-015) 출근 여부는 따로 보지 않는다. 메인 스레드 전용.
 */
public final class UniformSpeedService {
    private static final long TICKS = 20L;

    private final JavaPlugin plugin;
    private UniformSpeed rules;
    private final NamespacedKey key;
    private BukkitTask task;

    public UniformSpeedService(JavaPlugin plugin, UniformSpeed rules) {
        this.plugin = plugin;
        this.rules = rules;
        this.key = new NamespacedKey(plugin, "medical_uniform_speed");
    }

    public void enable() {
        if (!rules.active()) {
            return;
        }
        task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, TICKS, TICKS);
    }

    /** 다시 읽은 근무복 규칙으로 바꾼다. 꺼지면 붙어 있던 속도를 지운다. 메인 스레드. */
    public void reload(UniformSpeed next) {
        disable();
        rules = next;
        enable();
    }

    public void disable() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        for (var player : plugin.getServer().getOnlinePlayers()) {
            var speed = player.getAttribute(Attribute.MOVEMENT_SPEED);
            if (speed != null) {
                speed.removeModifier(key);
            }
        }
    }

    private void tick() {
        for (var player : plugin.getServer().getOnlinePlayers()) {
            sync(player);
        }
    }

    private void sync(Player player) {
        var speed = player.getAttribute(Attribute.MOVEMENT_SPEED);
        if (speed == null) {
            return;
        }
        double wanted = rules.bonus(wornPieces(player));
        var current = speed.getModifier(key);
        if (current != null) {
            if (Math.abs(current.getAmount() - wanted) < 1e-9) {
                return;
            }
            speed.removeModifier(key);
        }
        if (wanted > 0) {
            speed.addTransientModifier(new AttributeModifier(key, wanted, AttributeModifier.Operation.MULTIPLY_SCALAR_1));
        }
    }

    private int wornPieces(Player player) {
        int pieces = 0;
        for (ItemStack item : player.getInventory().getArmorContents()) {
            if (rules.isUniform(CustomItems.id(item))) {
                pieces++;
            }
        }
        return pieces;
    }
}
