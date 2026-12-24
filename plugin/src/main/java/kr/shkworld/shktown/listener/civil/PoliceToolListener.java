package kr.shkworld.shktown.listener.civil;

import kr.shkworld.shktown.core.civil.PoliceTools;
import kr.shkworld.shktown.core.civil.Restraints;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Snowball;
import org.bukkit.event.Event.Result;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * 전기충격기, 테이저건, 수갑 (CIVIL-REQ-031·032). 근무 중인 경찰이 손에 들고 우클릭해 쓴다. 맞은 사람이 움직이지 못하는 것은
 * {@link RestraintListener}가 한다.
 */
public final class PoliceToolListener implements Listener {
    /** 체포가 끝났을 때 할 일. 교도소와 형량이 생기면 여기에 잇는다. */
    public interface ArrestHandler {
        void arrested(Player officer, Player suspect);
    }

    /** 경찰인지, 기절했는지, 흉조가 걸렸는지 묻는다. */
    public record Checks(Predicate<Player> police, Predicate<UUID> fainted, Predicate<UUID> omened) {}

    /** 쏜 직후에는 결과 안내가 재사용 대기 안내로 덮이지 않게 한다. */
    private static final long RESULT_MILLIS = 1_000;

    private record Shot(UUID officer, Location from) {}

    private final JavaPlugin plugin;
    private final Restraints restraints;
    private final Checks checks;
    private final Messages messages;
    private final ArrestHandler handler;
    private PoliceTools config;
    /** 마지막으로 쏜 시각. 전기충격기와 테이저건이 함께 쓴다. */
    private final Map<UUID, Long> fired = new HashMap<>();
    /** 날아가는 테이저건 투사체. */
    private final Map<UUID, Shot> shots = new HashMap<>();

    public PoliceToolListener(JavaPlugin plugin, PoliceTools config, Restraints restraints, Checks checks, Messages messages,
                              ArrestHandler handler) {
        this.plugin = plugin;
        this.config = config;
        this.restraints = restraints;
        this.checks = checks;
        this.messages = messages;
        this.handler = handler;
    }

    public void reload(PoliceTools next) {
        config = next;
    }

    /** 체포할 때 없애는 도난품. */
    public List<String> stolen() {
        return config.handcuff().confiscate();
    }

    // ---------------------------------------------------------------- 우클릭

    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || !event.getAction().isRightClick() || event.useItemInHand() == Result.DENY
                || !shooter(CustomItems.id(event.getItem()))) {
            return;
        }
        event.setCancelled(true);
        shoot(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        var player = event.getPlayer();
        var id = CustomItems.id(player.getInventory().getItemInMainHand());
        if (shooter(id)) {
            event.setCancelled(true);
            shoot(player);
        } else if (config.handcuff().item().equals(id)) {
            event.setCancelled(true);
            if (event.getRightClicked() instanceof Player target && real(target)) {
                cuff(player, target);
            }
        }
    }

    private boolean shooter(String id) {
        return config.stunGun().item().equals(id) || config.taser().item().equals(id);
    }

    // ---------------------------------------------------------------- 전기충격기와 테이저건

    private void shoot(Player officer) {
        if (!checks.police().test(officer)) {
            officer.sendActionBar(messages.get("civil.tools.not-police"));
            return;
        }
        long now = System.currentTimeMillis();
        long since = now - fired.getOrDefault(officer.getUniqueId(), 0L);
        long left = config.cooldownSeconds() * 1000L - since;
        if (left > 0) {
            if (since > RESULT_MILLIS) {
                officer.sendActionBar(messages.get("civil.tools.cooldown", "seconds", (left + 999) / 1000));
            }
            return;
        }
        var held = officer.getInventory().getItemInMainHand();
        if (config.stunGun().item().equals(CustomItems.id(held))) {
            fired.put(officer.getUniqueId(), now);
            stunGun(officer, held);
        } else if (CustomItems.count(officer, config.taser().cartridge()) < 1) {
            officer.sendActionBar(messages.get("civil.tools.no-cartridge"));
        } else {
            fired.put(officer.getUniqueId(), now);
            CustomItems.take(officer, Map.of(config.taser().cartridge(), 1));
            taser(officer);
        }
    }

    private void stunGun(Player officer, ItemStack held) {
        wear(officer, held);
        var eye = officer.getEyeLocation();
        var world = officer.getWorld();
        var hit = world.rayTrace(eye, eye.getDirection(), config.stunGun().range(), FluidCollisionMode.NEVER, true, 0.2,
                entity -> !entity.equals(officer) && entity instanceof Player target && officer.canSee(target) && hittable(target));
        double reach = hit == null ? config.stunGun().range() : hit.getHitPosition().distance(eye.toVector());
        for (double at = 0.5; at <= reach; at += 0.25) {
            world.spawnParticle(Particle.ELECTRIC_SPARK, eye.clone().add(eye.getDirection().multiply(at)), 1, 0, 0, 0, 0);
        }
        world.playSound(eye, Sound.ENTITY_BEE_STING, 0.8f, 1.8f);
        if (hit != null && hit.getHitEntity() instanceof Player target) {
            stun(officer, target);
        } else {
            officer.sendActionBar(messages.get("civil.tools.missed"));
        }
    }

    /** 쓴 횟수는 내구도로 보인다. 정한 횟수를 다 쓰면 사라진다. */
    private void wear(Player officer, ItemStack held) {
        int uses = config.stunGun().uses();
        int used = held.getItemMeta() instanceof Damageable meta && meta.hasDamage() ? meta.getDamage() + 1 : 1;
        if (used >= uses) {
            officer.getInventory().setItemInMainHand(null);
            officer.playSound(officer, Sound.ENTITY_ITEM_BREAK, 1, 1);
            messages.send(officer, "civil.tools.stun-gun-spent");
            return;
        }
        held.editMeta(Damageable.class, meta -> {
            meta.setMaxDamage(uses);
            meta.setDamage(used);
        });
        officer.getInventory().setItemInMainHand(held);
    }

    private void taser(Player officer) {
        var from = officer.getEyeLocation();
        var speed = config.taser().speed();
        var shot = officer.launchProjectile(Snowball.class, from.getDirection().multiply(speed), ball -> {
            ball.setGravity(false);
            ball.setPersistent(false);
            ball.setItem(CustomItems.create(config.taser().cartridge(), 1));
        });
        shots.put(shot.getUniqueId(), new Shot(officer.getUniqueId(), from));
        officer.getWorld().playSound(from, Sound.ENTITY_FIREWORK_ROCKET_BLAST, 0.7f, 1.8f);
        double range = config.taser().range();
        shot.getScheduler().runAtFixedRate(plugin, task -> {
            shot.getWorld().spawnParticle(Particle.ELECTRIC_SPARK, shot.getLocation(), 2, 0.05, 0.05, 0.05, 0);
            if (shot.getLocation().distance(from) >= range) {
                task.cancel();
                shots.remove(shot.getUniqueId());
                shot.remove();
                officer.sendActionBar(messages.get("civil.tools.missed"));
            }
        }, () -> shots.remove(shot.getUniqueId()), 1, 1);
    }

    /** 투사체는 피해도 밀치기도 주지 않는다. 사람이 아닌 것에 맞으면 그 자리에서 사라진다. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onHit(ProjectileHitEvent event) {
        var shot = shots.get(event.getEntity().getUniqueId());
        if (shot == null) {
            return;
        }
        event.setCancelled(true);
        var officer = plugin.getServer().getPlayer(shot.officer());
        if (officer != null && event.getHitEntity() instanceof Player hidden && !officer.canSee(hidden)) {
            return; // 숨은 운영진은 그대로 지나간다
        }
        shots.remove(event.getEntity().getUniqueId());
        event.getEntity().remove();
        if (officer == null) {
            return;
        }
        if (event.getHitEntity() instanceof Player target && hittable(target)
                && target.getBoundingBox().getCenter().distance(shot.from().toVector()) <= config.taser().range() + 1) {
            stun(officer, target);
        } else {
            officer.sendActionBar(messages.get("civil.tools.missed"));
        }
    }

    private void stun(Player officer, Player target) {
        long now = System.currentTimeMillis();
        hold(target);
        restraints.stun(target.getUniqueId(), now + config.helplessSeconds() * 1000L, now);
        var middle = target.getLocation().add(0, target.getHeight() / 2, 0);
        target.getWorld().spawnParticle(Particle.ELECTRIC_SPARK, middle, 25, 0.3, 0.6, 0.3, 0.05);
        target.getWorld().playSound(middle, Sound.ENTITY_BEE_STING, 1, 1.4f);
        officer.sendActionBar(messages.get("civil.tools.hit", "target", target.getName()));
        target.sendActionBar(messages.get("civil.tools.helpless", "seconds", config.helplessSeconds()));
    }

    /**
     * 열린 창과 타고 있던 말, 배, 수레에서 떼어 놓는다. 버스와 택시 좌석은 그대로 둔다. 커서에 든 물건이 가방에 들어가지 못하면
     * 바닥에 떨어져야 하므로 묶기 전에 부른다.
     */
    private static void hold(Player target) {
        target.closeInventory();
        if (target.getVehicle() instanceof org.bukkit.entity.Vehicle) {
            target.leaveVehicle();
        }
    }

    // ---------------------------------------------------------------- 수갑

    private void cuff(Player officer, Player suspect) {
        if (!checks.police().test(officer)) {
            officer.sendActionBar(messages.get("civil.tools.not-police"));
            return;
        }
        var id = suspect.getUniqueId();
        long now = System.currentTimeMillis();
        switch (restraints.cuffing(id, checks.fainted().test(id), checks.omened().test(id), now)) {
            case ALREADY_ARRESTED -> officer.sendActionBar(messages.get("civil.tools.already-arrested", "target", suspect.getName()));
            case NOT_HELPLESS -> officer.sendActionBar(messages.get("civil.tools.not-helpless"));
            case NO_OMEN -> officer.sendActionBar(messages.get("civil.tools.no-omen", "target", suspect.getName()));
            case ALLOWED -> arrest(officer, suspect, now);
        }
    }

    private void arrest(Player officer, Player suspect, long now) {
        var cuffs = officer.getInventory().getItemInMainHand();
        cuffs.setAmount(cuffs.getAmount() - 1);
        officer.getInventory().setItemInMainHand(cuffs);
        int seconds = config.handcuff().holdSeconds();
        hold(suspect);
        restraints.arrest(suspect.getUniqueId(), now + seconds * 1000L);
        int goods = 0;
        for (var item : config.handcuff().confiscate()) {
            int count = CustomItems.count(suspect, item);
            if (count > 0) {
                CustomItems.take(suspect, Map.of(item, count));
                goods += count;
            }
        }
        handler.arrested(officer, suspect);
        suspect.getWorld().playSound(suspect.getLocation(), Sound.BLOCK_CHAIN_PLACE, 1, 1);
        plugin.getLogger().info("[경찰] 체포: 경찰=" + officer.getUniqueId() + ", 체포된 사람=" + suspect.getUniqueId()
                + ", 압수한 도난품 " + goods + "개");
        messages.send(officer, "civil.tools.arrested", "target", suspect.getName());
        messages.tell(suspect, "civil.tools.arrested-target", "officer", officer.getName(), "seconds", seconds);
    }

    // ----------------------------------------------------------------

    private boolean hittable(Player target) {
        return real(target) && target.getGameMode() != GameMode.SPECTATOR && target.getGameMode() != GameMode.CREATIVE
                && !checks.fainted().test(target.getUniqueId());
    }

    /** NPC도 플레이어 모습이다. 접속해 있는 사람만 센다. */
    private boolean real(Entity entity) {
        return entity.equals(plugin.getServer().getPlayer(entity.getUniqueId()));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        fired.remove(event.getPlayer().getUniqueId());
    }
}
