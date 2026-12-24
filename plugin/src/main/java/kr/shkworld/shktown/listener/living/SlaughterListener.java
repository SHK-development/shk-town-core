package kr.shkworld.shktown.listener.living;

import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.service.living.SlaughterModule;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.player.PlayerQuitEvent;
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
        var killer = entity.getKiller();
        boolean ownKill = killer != null && module.ownerOf(entity).filter(killer.getUniqueId()::equals).isPresent();
        module.killed(entity, killer);
        if (ownKill) {
            LivingWorkEvent.done(killer, kr.shkworld.shktown.core.vitals.Work.SLAUGHTER,
                    event.getDamageSource().isIndirect() ? "" : CustomItems.id(killer.getInventory().getItemInMainHand()));
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        var attacker = source(event.getDamager());
        if (event.getEntity() instanceof Player player) {
            // 동물 → 세션 플레이어: 바닐라 피해 대신 가상 체력 (SLAUGHTER-DEC-004). 즉사도 실제 사망 없이 세션 종료로 처리한다.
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
            } else if (!LivingWorkEvent.start(player, kr.shkworld.shktown.core.vitals.Work.SLAUGHTER,
                    CustomItems.id(player.getInventory().getItemInMainHand()))) {
                event.setCancelled(true); // 능력치가 0이면 도축 동물을 칠 수 없다 (POL-089). 안내는 능력치 쪽이 띄운다
            } else if (event.getEntity() instanceof org.bukkit.entity.LivingEntity living
                    && module.blockLethalHit(player, living, event.getFinalDamage())) {
                event.setCancelled(true);
            } else {
                module.struck(player, event.getEntity());
            }
        });
    }

    @EventHandler
    public void onJoin(org.bukkit.event.player.PlayerJoinEvent event) {
        module.joined(event.getPlayer());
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
