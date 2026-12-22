package kr.shkworld.shktown.listener.combat;

import java.util.function.IntSupplier;
import kr.shkworld.shktown.core.transit.CombatClock;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;

/** 플레이어끼리의 전투를 기록해 전투 상태를 알려 준다 (TRANSIT-REQ-080). 화살처럼 떨어진 곳에서 맞힌 것도 센다. */
public final class CombatTracker implements Listener {
    private final CombatClock clock = new CombatClock();
    private final IntSupplier seconds;

    /** @param seconds 마지막 전투 뒤 전투 상태로 보는 시간(초) */
    public CombatTracker(IntSupplier seconds) {
        this.seconds = seconds;
    }

    public boolean fighting(Player player) {
        return clock.fighting(player.getUniqueId(), seconds.getAsInt(), System.currentTimeMillis());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent event) {
        if (event.getEntity() instanceof Player victim && event.getDamageSource().getCausingEntity() instanceof Player attacker
                && !attacker.equals(victim)) {
            clock.fought(attacker.getUniqueId(), victim.getUniqueId(), System.currentTimeMillis());
        }
    }
}
