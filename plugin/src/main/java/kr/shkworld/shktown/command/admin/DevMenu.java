package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * 명령어를 몰라도 쓰는 개발 GUI ({@code /shkdev}를 인자 없이 입력, POLICIES-POL-114 ⑥). 화면 구성과 클릭 처리는
 * {@link DevMenuModel}이 맡고, 이 클래스는 인벤토리로 그리고 클릭을 넘긴다. 메뉴가 열려 있는 동안 위·아래 인벤토리의 모든
 * 클릭·드래그를 막아 아이템을 꺼내거나 옮길 수 없다. 지급되는 아이템은 {@link DevActions#giveItem}이 새로 만들어 준다.
 */
public final class DevMenu implements Listener {
    private static final class Holder implements InventoryHolder {
        private final DevMenuModel model;
        private Inventory inventory;

        Holder(DevMenuModel model) {
            this.model = model;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final JavaPlugin plugin;
    private final Messages messages;
    private final DevActions actions;
    private final DevMenuModel.Settings settings;
    private final Supplier<List<String>> itemIds;
    /** 열 때와 클릭할 때마다 확인한다 (config dev-commands.enabled와 shktown.dev 권한). */
    private final Predicate<Player> allowed;

    public DevMenu(JavaPlugin plugin, Messages messages, DevActions actions, Supplier<List<String>> itemIds,
                   Predicate<Player> allowed) {
        this(plugin, messages, actions, settings(plugin.getConfig()), itemIds, allowed);
    }

    DevMenu(JavaPlugin plugin, Messages messages, DevActions actions, DevMenuModel.Settings settings,
            Supplier<List<String>> itemIds, Predicate<Player> allowed) {
        this.plugin = plugin;
        this.messages = messages;
        this.actions = actions;
        this.settings = settings;
        this.itemIds = itemIds;
        this.allowed = allowed;
    }

    /** config.yml dev-commands.gui. 값이 없거나 잘못되면 기본값을 쓴다. */
    static DevMenuModel.Settings settings(org.bukkit.configuration.Configuration config) {
        var defaults = DevMenuModel.Settings.defaults();
        var steps = config.getLongList("dev-commands.gui.money-steps");
        return new DevMenuModel.Settings(steps.isEmpty() ? defaults.moneySteps() : steps,
                config.getInt("dev-commands.gui.item-amount", defaults.itemAmount()),
                config.getInt("dev-commands.gui.item-shift-amount", defaults.shiftAmount()),
                config.getString("dev-commands.gui.item-prefix", defaults.itemPrefix()));
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    public void open(Player player) {
        if (!allowed.test(player)) {
            player.sendMessage(messages.get("common.no-permission"));
            return;
        }
        show(player, new DevMenuModel(actions, settings, itemIds.get()));
    }

    private void show(Player player, DevMenuModel model) {
        var holder = new Holder(model);
        holder.inventory = Bukkit.createInventory(holder, model.size(), messages.get(model.titleKey(), model.titleArgs().toArray()));
        render(holder);
        player.openInventory(holder.inventory);
    }

    private void render(Holder holder) {
        holder.inventory.clear();
        for (var button : holder.model.buttons()) {
            holder.inventory.setItem(button.slot(), icon(button));
        }
    }

    private ItemStack icon(DevMenuModel.Button button) {
        ItemStack item = null;
        if (button.itemId() != null) {
            try {
                item = CustomItems.create(button.itemId(), 1);
            } catch (RuntimeException | LinkageError unavailable) {
                // CraftEngine이 없거나 ID가 사라졌으면 종이로 대신 보여 준다 (지급은 클릭 때 다시 확인한다)
            }
        }
        if (item == null) {
            item = new ItemStack(button.icon());
        }
        item.setAmount(button.amount());
        var meta = item.getItemMeta();
        if (button.title() != null) {
            meta.displayName(messages.get(button.title(), button.args().toArray()).decoration(TextDecoration.ITALIC, false));
        }
        meta.lore(button.lore() == null ? null
                : List.<Component>of(messages.get(button.lore(), button.args().toArray()).decoration(TextDecoration.ITALIC, false)));
        item.setItemMeta(meta);
        return item;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Holder holder)) {
            return;
        }
        // 메뉴가 열려 있는 동안에는 위·아래 인벤토리 모든 클릭(시프트·숫자키·더블클릭·드롭 포함)을 막는다.
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)
                || event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        var kind = switch (event.getClick()) {
            case LEFT, RIGHT, CREATIVE -> DevMenuModel.ClickKind.NORMAL;
            case SHIFT_LEFT, SHIFT_RIGHT -> DevMenuModel.ClickKind.SHIFT;
            default -> null;
        };
        if (kind == null) {
            return;
        }
        if (!allowed.test(player)) {
            plugin.getServer().getScheduler().runTask(plugin, () -> player.closeInventory());
            return;
        }
        switch (holder.model.click(player, event.getRawSlot(), kind)) {
            case REDRAW -> render(holder);
            case REOPEN -> plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (player.isOnline() && player.getOpenInventory().getTopInventory().getHolder() == holder) {
                    show(player, holder.model);
                }
            });
            case NONE -> { }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Holder) {
            event.setCancelled(true);
        }
    }

    /** 호퍼 등이 메뉴 인벤토리를 건드릴 일은 없지만 방어적으로 막는다. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onMove(InventoryMoveItemEvent event) {
        if (event.getSource().getHolder() instanceof Holder || event.getDestination().getHolder() instanceof Holder) {
            event.setCancelled(true);
        }
    }
}
