package kr.shkworld.shktown.listener.item;

import java.util.logging.Level;
import kr.shkworld.shktown.config.item.LootBoxConfig;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.listener.living.LifeExperienceGainedEvent;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** 생활 상자에서 나온 수련서를 쓰는 처리와, 아직 기능이 없는 배낭·트럭 차키의 안내 (LIFEBOX-REQ-005, 008). */
public final class LifeManuals implements Listener {
    private final JavaPlugin plugin;
    private final Messages messages;
    private final ServiceGate gate;
    private final PlayerTasks tasks;
    private final LifeLicenseRepository licenses;
    private LootBoxConfig config;

    public LifeManuals(JavaPlugin plugin, Messages messages, ServiceGate gate, PlayerTasks tasks,
                       LifeLicenseRepository licenses, LootBoxConfig config) {
        this.plugin = plugin;
        this.messages = messages;
        this.gate = gate;
        this.tasks = tasks;
        this.licenses = licenses;
        this.config = config;
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    public void reload(LootBoxConfig next) {
        config = next;
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(PlayerInteractEvent event) {
        if (!event.getAction().isRightClick() || event.useItemInHand() == Event.Result.DENY || event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        var id = CustomItems.id(event.getItem());
        var manual = config.manuals().get(id);
        if (manual != null) {
            event.setCancelled(true);
            use(event.getPlayer(), id, manual);
        } else if (config.locked().contains(id)) {
            event.setUseItemInHand(Event.Result.DENY);
            event.getPlayer().sendActionBar(messages.get("life-manual.locked"));
        }
    }

    /**
     * 한 장을 먼저 손에서 빼고 경험치를 적립한다. 적립하는 동안 같은 장을 옮기거나 다시 쓸 수 없다. 적립하지 못하면
     * 돌려준다. 저장은 적립한 뒤에 하므로 그 사이에 서버가 꺼지면 수련서가 남는다.
     */
    private void use(Player player, String id, LootBoxConfig.Manual manual) {
        if (!gate.accepting()) {
            messages.show(player, gate.refusal());
            return;
        }
        var playerId = player.getUniqueId();
        if (tasks.busy(playerId)) {
            return;
        }
        var hand = player.getInventory().getItemInMainHand();
        var used = hand.asOne();
        player.getInventory().setItemInMainHand(hand.getAmount() == 1 ? null : hand.asQuantity(hand.getAmount() - 1));
        try {
            tasks.run(playerId, connection -> licenses.grantExperience(connection, playerId, manual.license(), manual.experience()),
                    granted -> {
                        if (granted <= 0) {
                            giveBack(player, used, granted < 0 ? "life-manual.no-license" : "life-manual.full");
                            return;
                        }
                        plugin.getLogger().info("[수련서] player=" + playerId + ", item=" + id + ", xp=" + granted);
                        if (player.isOnline()) {
                            player.saveData();
                        }
                        plugin.getServer().getPluginManager()
                                .callEvent(new LifeExperienceGainedEvent(playerId, manual.license(), granted));
                    }, () -> giveBack(player, used, "life-manual.failed"));
        } catch (RuntimeException error) {
            plugin.getLogger().log(Level.WARNING, "[수련서] 적립을 시작하지 못했습니다: player=" + playerId, error);
            giveBack(player, used, "life-manual.failed");
        }
    }

    private void giveBack(Player player, ItemStack used, String reason) {
        if (player.isOnline()) {
            CustomItems.give(player, used);
            player.sendActionBar(messages.get(reason));
            return;
        }
        // 그 사이에 나갔으면 소지품에 넣을 수 없다. 서 있던 자리에 남긴다
        player.getWorld().dropItemNaturally(player.getLocation(), used);
        plugin.getLogger().warning("[수련서] 쓰지 못한 수련서를 나간 자리에 두었습니다: player=" + player.getUniqueId()
                + ", item=" + CustomItems.id(used));
    }
}
