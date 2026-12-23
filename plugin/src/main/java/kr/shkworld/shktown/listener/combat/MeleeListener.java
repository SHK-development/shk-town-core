package kr.shkworld.shktown.listener.combat;

import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import kr.shkworld.shktown.core.combat.MeleeRules;
import kr.shkworld.shktown.core.vitals.BuffEffect;
import kr.shkworld.shktown.core.vitals.BuffLookup;
import kr.shkworld.shktown.core.vitals.BuffMath;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * 근접 공격 공통 규칙: 공격 간격과 구분별 고정 피해 ({@link MeleeRules}). 작업(채광·벌목) 시간과는 별개다.
 * 원거리·미구현 전투 콘텐츠는 범위 밖이라 직접 근접 공격(ENTITY_ATTACK)만 다룬다.
 */
public final class MeleeListener implements Listener {
    private MeleeRules rules;
    private MeleeRules.Gate gate;
    private final BuffLookup buffs;

    public MeleeListener(MeleeRules rules, BuffLookup buffs) {
        this.buffs = buffs;
        rules(rules);
    }

    /** 다시 읽은 규칙으로 바꾼다. */
    public void rules(MeleeRules rules) {
        this.rules = rules;
        this.gate = new MeleeRules.Gate(rules.intervalTicks());
    }

    /** 공격 간격 안의 공격은 판정 전에 막는다. 간격은 플레이어 기준이라 아이템을 바꿔도 우회할 수 없다. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onAttack(PrePlayerAttackEntityEvent event) {
        if (!gate.allow(event.getPlayer().getUniqueId(), Bukkit.getCurrentTick())) {
            event.setCancelled(true);
        }
    }

    /** 휩쓸기는 대상을 늘리므로 막고, 직접 공격은 크리티컬·쿨다운 배율 없이 표의 피해에 근접 공격력 버프를 더한 값으로 고정한다. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Player player)) {
            return;
        }
        if (event.getCause() == DamageCause.ENTITY_SWEEP_ATTACK) {
            event.setCancelled(true);
            return;
        }
        if (event.getCause() != DamageCause.ENTITY_ATTACK) {
            return;
        }
        var held = player.getInventory().getItemInMainHand();
        double bonus = buffs.total(player.getUniqueId(), BuffEffect.DAMAGE_MELEE)
                + (held.isEmpty() ? buffs.total(player.getUniqueId(), BuffEffect.DAMAGE_FIST) : 0);
        rules.damageFor(held.isEmpty(), CustomItems.id(held)).ifPresent(damage -> event.setDamage(BuffMath.damage(damage, bonus)));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        gate.forget(event.getPlayer().getUniqueId());
    }
}
