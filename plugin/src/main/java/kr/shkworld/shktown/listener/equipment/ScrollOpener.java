package kr.shkworld.shktown.listener.equipment;

import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.listener.item.OpenGuard;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.equipment.EquipmentService;
import kr.shkworld.shktown.service.equipment.ScrollItems;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 알 수 없는 인첸트 서적과 개조서 꾸러미를 우클릭으로 열고 (ENCH-REQ-010·020), 개조서를 우클릭하면 개조 창을 연다. 여는 순간 종류와 등급,
 * 부위가 정해져 아이템에 남는다.
 */
public final class ScrollOpener implements Listener {
    private final JavaPlugin plugin;
    private final Messages messages;
    private final EquipmentService equipment;
    private final ServiceGate gate;
    private final ModBench bench;
    private final OpenGuard guard;

    public ScrollOpener(JavaPlugin plugin, Messages messages, EquipmentService equipment, ServiceGate gate, ModBench bench,
                        OpenGuard guard) {
        this.plugin = plugin;
        this.messages = messages;
        this.equipment = equipment;
        this.gate = gate;
        this.bench = bench;
        this.guard = guard;
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(PlayerInteractEvent event) {
        if (!event.getAction().isRightClick() || event.useItemInHand() == Event.Result.DENY || event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        var options = equipment.options();
        var id = CustomItems.id(event.getItem());
        if (id.isEmpty()) {
            return;
        }
        var player = event.getPlayer();
        boolean marked = id.equals(options.items().scroll()) || id.equals(options.items().book());
        if (guard.justOpened(player) && (marked || options.books().containsKey(id) || options.packs().containsKey(id))) {
            event.setCancelled(true);
            return;
        }
        if (id.equals(options.items().scroll())) {
            event.setCancelled(true);
            if (ScrollItems.scroll(event.getItem(), options).isEmpty()) {
                player.sendActionBar(messages.get("scroll.unknown"));
            } else {
                bench.open(player, player.getInventory().getHeldItemSlot());
            }
            return;
        }
        if (id.equals(options.items().book())) {
            event.setCancelled(true);
            player.sendActionBar(messages.get("scroll.use-book"));
            return;
        }
        var book = options.books().get(id);
        var pack = options.packs().get(id);
        if (book == null && pack == null) {
            return;
        }
        event.setCancelled(true);
        if (!gate.accepting()) {
            messages.show(player, gate.refusal());
            return;
        }
        var random = ThreadLocalRandom.current();
        if (book != null) {
            var enchant = book.enchants().roll(random);
            var opened = new ScrollItems.Book(UUID.randomUUID(), enchant, enchant.chance().roll(random), book.categories().roll(random));
            open(player, id, ScrollItems.create(opened, options, equipment.tooltip(), messages),
                    opened.title() + " " + opened.category().label());
        } else {
            var mod = pack.roll(random);
            var opened = new ScrollItems.Scroll(UUID.randomUUID(), mod, mod.rollTarget(random), options.modding().tries());
            open(player, id, ScrollItems.create(opened, options, equipment.tooltip(), messages),
                    mod.id() + " " + opened.target().label());
        }
    }

    /** 1개를 쓰고 내용을 준다. 내용이 들어갈 자리가 없으면 열지 않는다. */
    private void open(Player player, String id, ItemStack content, String note) {
        var hand = player.getInventory().getItemInMainHand();
        if (hand.getAmount() == 1) {
            player.getInventory().setItemInMainHand(content);
        } else if (CustomItems.canReceive(player, content)) {
            player.getInventory().setItemInMainHand(hand.asQuantity(hand.getAmount() - 1));
            CustomItems.give(player, content);
        } else {
            player.sendActionBar(messages.get("scroll.no-space"));
            return;
        }
        guard.opened(player);
        player.saveData();
        player.sendActionBar(messages.get("scroll.opened", "item", content.effectiveName()));
        plugin.getLogger().info("[장비] 개봉 player=" + player.getUniqueId() + ", item=" + id + " → " + note);
    }
}
