package kr.shkworld.shktown.listener.living;

import kr.shkworld.shktown.service.living.SlaughterModule;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.world.EntitiesLoadEvent;

/**
 * 도축장 이벤트 (slaughter.md 5.3). 판단은 {@link SlaughterModule}이 하고 여기서는 Bukkit 이벤트를 옮기기만 한다.
 */
public final class SlaughterListener implements Listener {
    private final SlaughterModule module;

    public SlaughterListener(SlaughterModule module) {
        this.module = module;
    }

    /** 도축 몹의 바닐라 드롭·경험치 구슬은 항상 비운다 (보상은 Core만 준다, 이중 지급 방지). */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onAnimalDeath(EntityDeathEvent event) {
        var entity = event.getEntity();
        if (entity instanceof Player || !module.isSlaughterAnimal(entity)) {
            return;
        }
        event.getDrops().clear();
        event.setDroppedExp(0);
        module.killed(entity, entity.getKiller());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        var attacker = source(event.getDamager());
        if (event.getEntity() instanceof Player player) {
            // 동물 → 세션 플레이어: 바닐라 피해 대신 가상 체력 (SLAUGHTER-DEC-004).
            if (module.attacked(player, attacker)) {
                event.setDamage(0);
                return;
            }
            // 세션 동물은 소유자가 아닌 플레이어를 공격하지 못한다 (세션 격리, 양방향).
            if (module.ownerOf(attacker).filter(owner -> !owner.equals(player.getUniqueId())).isPresent()) {
                event.setCancelled(true);
                return;
            }
        }
        // 소유자가 아닌 플레이어(와 다른 엔티티)는 세션 동물을 공격하지 못한다.
        module.ownerOf(event.getEntity()).ifPresent(owner -> {
            if (!(attacker instanceof Player player) || !player.getUniqueId().equals(owner)) {
                event.setCancelled(true);
            }
        });
    }

    /** 도축장 사망은 아이템·레벨을 유지한다 (공통 사망 시스템 전 임시 정책, 개발자 2026-12-09). */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPlayerDeath(PlayerDeathEvent event) {
        var player = event.getEntity();
        boolean inSession = module.inSession(player);
        // 같은 틱에 사망 이벤트가 또 오면 세션은 이미 끝났다. 방금 사망한 플레이어도 보호한다.
        if (!inSession && !module.protectsDeath(player)) {
            return;
        }
        event.setKeepInventory(true);
        event.getDrops().clear();
        event.setKeepLevel(true);
        event.setDroppedExp(0);
        if (inSession) {
            module.died(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onRespawn(PlayerRespawnEvent event) {
        module.respawnFor(event.getPlayer()).ifPresent(event::setRespawnLocation);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        module.quit(event.getPlayer());
    }

    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        module.removeOrphans(event.getEntities());
    }

    private static Entity source(Entity damager) {
        if (damager instanceof Projectile projectile && projectile.getShooter() instanceof Entity shooter) {
            return shooter;
        }
        return damager;
    }
}
