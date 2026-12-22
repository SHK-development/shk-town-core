package kr.shkworld.shktown.listener.civil;

import kr.shkworld.shktown.core.civil.PoliceRules;
import kr.shkworld.shktown.core.civil.SprintTracker;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.civil.CivilService;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.UUID;

/**
 * 경찰 전력질주 (CIVIL-REQ-025): 출근 중인 경찰(청장 포함)이 Shift를 연달아 누르면 속도 효과를 받는다. 입력 판정과 대기시간은
 * {@link SprintTracker}가 하고(대기시간은 메모리에만 있다), 여기서는 이벤트를 연결하고 효과를 준다·없앤다.
 */
public final class PoliceSprintListener implements Listener {
    private final JavaPlugin plugin;
    private final CivilService civil;
    private PoliceRules rules;
    private final Messages messages;
    private final SprintTracker tracker;
    private PotionEffectType effect;

    public PoliceSprintListener(JavaPlugin plugin, CivilService civil, PoliceRules rules, Messages messages) {
        this.plugin = plugin;
        this.civil = civil;
        this.rules = rules;
        this.messages = messages;
        this.tracker = new SprintTracker(rules.sprint());
        this.effect = effect(rules);
    }

    /** @throws IllegalArgumentException 없는 효과일 때 */
    public static PotionEffectType effect(PoliceRules rules) {
        var key = NamespacedKey.fromString(rules.sprint().effect());
        var type = key == null ? null : PotionEffectType.getByKey(key);
        if (type == null) {
            throw new IllegalArgumentException("police.sprint.effect가 없는 효과입니다: " + rules.sprint().effect());
        }
        return type;
    }

    /** 다음 발동부터 새 값을 쓴다. 이미 걸린 대기시간은 그대로다. 메인 스레드. */
    public void reload(PoliceRules next) {
        var nextEffect = effect(next);
        rules = next;
        effect = nextEffect;
        tracker.rules(next.sprint());
    }

    public void enable() {
        civil.onDutyEnd(this::dutyEnded);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSneak(PlayerToggleSneakEvent event) {
        var player = event.getPlayer();
        if (!event.isSneaking() || !civil.working(player, rules.agency())) {
            return;
        }
        long now = System.currentTimeMillis();
        switch (tracker.tap(player.getUniqueId(), now)) {
            case ACTIVATED -> {
                var sprint = rules.sprint();
                player.addPotionEffect(new PotionEffect(effect, sprint.seconds() * 20, sprint.amplifier(), false, false, true));
                player.sendActionBar(messages.get("civil.sprint.start", "seconds", sprint.seconds()));
            }
            case COOLING -> player.sendActionBar(messages.get("civil.sprint.cooldown",
                    "seconds", (tracker.remainingMs(player.getUniqueId(), now) + 999) / 1000));
            case COUNTED -> { }
        }
    }

    /** 퇴근하면 효과를 없앤다 (대기시간은 그대로). */
    private void dutyEnded(UUID id) {
        stop(id);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        stop(event.getPlayer().getUniqueId());
        tracker.release(event.getPlayer().getUniqueId(), System.currentTimeMillis());
    }

    private void stop(UUID id) {
        if (tracker.stop(id, System.currentTimeMillis())) {
            Player player = plugin.getServer().getPlayer(id);
            if (player != null) {
                player.removePotionEffect(effect);
            }
        }
    }
}
