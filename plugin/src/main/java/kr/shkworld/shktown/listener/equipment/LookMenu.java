package kr.shkworld.shktown.listener.equipment;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import kr.shkworld.shktown.core.credit.CreditTypes;
import kr.shkworld.shktown.core.equipment.EquipSlot;
import kr.shkworld.shktown.listener.OwnNotice;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.equipment.EquipmentService;
import kr.shkworld.shktown.service.equipment.EquipmentService.Outcome;
import kr.shkworld.shktown.service.equipment.EquipmentService.Worn;
import kr.shkworld.shktown.service.equipment.LookService;
import kr.shkworld.shktown.service.equipment.LookUnlock;
import kr.shkworld.shktown.task.PlayerTasks;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** 외형 장비창 (EQUIP-REQ-010~013). 칸 배치는 리소스팩 배경 equip_look_locked·equip_look_open과 같아야 한다. */
public final class LookMenu implements Listener {
    private static final int SIZE = 54;
    private static final int[] UNLOCK = {47, 48, 49, 50, 51, 52, 53};
    private static final Map<EquipSlot, Integer> CELLS = new EnumMap<>(EquipSlot.class);
    private static final Map<Integer, EquipSlot> SLOTS = new HashMap<>();
    /** 숨기기 단추는 부위 칸의 바로 오른쪽이다. */
    private static final Map<Integer, EquipSlot> EYES = new HashMap<>();

    static {
        cells(11, EquipSlot.HEAD, EquipSlot.OUTER, EquipSlot.LEGS, EquipSlot.FEET);
        cells(13, EquipSlot.TOP, EquipSlot.HANDS, EquipSlot.WAIST, EquipSlot.BACK);
        cells(16, EquipSlot.EYES, EquipSlot.NOSE, EquipSlot.MOUTH);
    }

    private static void cells(int first, EquipSlot... slots) {
        for (var slot : slots) {
            CELLS.put(slot, first);
            SLOTS.put(first, slot);
            EYES.put(first + 1, slot);
            first += 9;
        }
    }

    /** 이 창은 안내를 자기 제목으로 보여 준다 ({@code MenuNotice}가 건너뛴다). */
    public static boolean owns(InventoryHolder holder) {
        return holder instanceof Menu;
    }

    private static final class Menu implements InventoryHolder, OwnNotice {
        private Inventory inventory;
        private int noticedAt = -1;
        /** 한 번 눌러 확인을 기다리는 해금 가격. 아직 누르지 않았으면 0 */
        private long confirming;

        @Override
        public Inventory getInventory() {
            return inventory;
        }

        @Override
        public int noticedAt() {
            return noticedAt;
        }
    }

    private final JavaPlugin plugin;
    private final Messages messages;
    private final EquipmentService equipment;
    private final LookService looks;
    private final EquipmentMenu wear;
    /** 크레딧을 쓸 수 없으면 null */
    private final LookUnlock unlock;
    private final PlayerTasks tasks;

    public LookMenu(JavaPlugin plugin, Messages messages, EquipmentService equipment, LookService looks, EquipmentMenu wear,
                    LookUnlock unlock, PlayerTasks tasks) {
        this.plugin = plugin;
        this.messages = messages;
        this.equipment = equipment;
        this.looks = looks;
        this.wear = wear;
        this.unlock = unlock;
        this.tasks = tasks;
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        wear.looks(this::open);
    }

    /** 해금 기록을 읽는다. 실패하면 잠긴 것으로 보이고, 다시 해금을 눌러도 결제되지 않고 풀린다. */
    public void loadUnlock(Player player) {
        if (unlock == null) {
            return;
        }
        var id = player.getUniqueId();
        tasks.runSelfConnecting(id, () -> unlock.unlocked(id), unlocked -> {
            if (unlocked && player.isOnline()) {
                looks.unlock(player);
            }
        }, () -> {});
    }

    public void open(Player player) {
        open(player, looks.onDuty(player) ? messages.get("equipment-look.notice.on-duty") : null, 0);
    }

    private void open(Player player, Component notice, long confirming) {
        var menu = new Menu();
        menu.noticedAt = notice == null ? -1 : Bukkit.getCurrentTick();
        menu.confirming = confirming;
        var state = looks.unlocked(player) ? "open" : "locked";
        menu.inventory = plugin.getServer().createInventory(menu, SIZE, notice == null ? messages.get("equipment-look.title." + state)
                : messages.get("equipment-look.title-notice." + state, "text", notice));
        draw(player, menu.inventory);
        player.openInventory(menu.inventory);
    }

    private void draw(Player player, Inventory inventory) {
        inventory.clear();
        var worn = looks.looks(player);
        var unreadable = looks.unreadable(player);
        CELLS.forEach((slot, cell) -> {
            inventory.setItem(cell, look(player, slot, worn, unreadable.contains(slot)));
            boolean hidden = looks.hidden(player, slot);
            var state = hidden ? "hidden" : "shown";
            inventory.setItem(cell + 1, EquipmentMenu.icon(hidden ? "shktown:equip_eye_off" : "shktown:equip_eye_on",
                    hidden ? Material.RED_DYE : Material.LIME_DYE, messages.get("equipment-look." + state, "slot", slot.label()),
                    List.of(messages.get("equipment-look." + state + "-hint"))));
        });
        for (int cell : EquipmentMenu.WEAR_TAB) {
            inventory.setItem(cell, EquipmentMenu.blank(messages.get("equipment.menu-wear-tab"), List.of()));
        }
        for (int cell : EquipmentMenu.LOOK_TAB) {
            inventory.setItem(cell, EquipmentMenu.blank(messages.get("equipment.menu-look-tab"), List.of()));
        }
        if (!looks.unlocked(player)) {
            for (int cell : UNLOCK) {
                inventory.setItem(cell, EquipmentMenu.blank(messages.get("equipment-look.unlock", "price", price()),
                        List.of(messages.get("equipment-look.unlock-hint"))));
            }
        }
    }

    private ItemStack look(Player player, EquipSlot slot, List<Worn> worn, boolean unreadable) {
        var piece = worn.stream().filter(other -> other.slots().contains(slot)).findFirst().orElse(null);
        if (piece != null && piece.home() == slot) {
            var icon = piece.item().clone();
            icon.editMeta(meta -> {
                var lore = meta.lore() == null ? new ArrayList<Component>() : new ArrayList<>(meta.lore());
                lore.add(EquipmentMenu.plain(messages.get("equipment-look.take")));
                meta.lore(lore);
            });
            return icon;
        }
        if (piece != null) {
            return EquipmentMenu.icon("shktown:equip_blocked", Material.GRAY_STAINED_GLASS_PANE,
                    messages.get("equipment.menu-blocked", "item", piece.item().effectiveName()), List.of());
        }
        if (unreadable) {
            return EquipmentMenu.icon("shktown:equip_blocked", Material.BARRIER, messages.get("equipment.menu-unreadable"), List.of());
        }
        if (!looks.unlocked(player)) {
            return EquipmentMenu.icon("shktown:equip_lock", Material.IRON_BARS,
                    messages.get("equipment-look.locked-slot", "slot", slot.label()), List.of());
        }
        return EquipmentMenu.icon("shktown:equip_slot_" + slot.id(), Material.LIGHT_GRAY_STAINED_GLASS_PANE,
                messages.get("equipment.menu-empty", "slot", slot.label()), List.of(messages.get("equipment-look.empty-hint")));
    }

    private String price() {
        return number(equipment.config().lookPrice());
    }

    private static String number(long value) {
        return String.format(Locale.KOREA, "%,d", value);
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Menu) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Menu menu)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || event.getClickedInventory() == null
                || (event.getClick() != ClickType.LEFT && event.getClick() != ClickType.RIGHT)) {
            return;
        }
        boolean own = event.getClickedInventory() != menu.inventory;
        int cell = event.getSlot();
        // 이벤트 안에서는 인벤토리를 바꾸지 않는다. 화면이 그대로일 때만 처리한다.
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (player.isOnline() && viewing(player, menu)) {
                clicked(player, menu, own, cell);
            }
        });
    }

    private static boolean viewing(Player player, Menu menu) {
        return player.getOpenInventory().getTopInventory().getHolder() == menu;
    }

    private void clicked(Player player, Menu menu, boolean own, int cell) {
        if (own) {
            var item = cell < 36 ? player.getInventory().getItem(cell) : null;
            if (item != null && !item.isEmpty()) {
                show(player, menu, looks.put(player, cell));
            }
        } else if (SLOTS.containsKey(cell)) {
            var outcome = looks.take(player, SLOTS.get(cell));
            if (outcome.result() != EquipmentService.Result.EMPTY) {
                show(player, menu, outcome);
            }
        } else if (EYES.containsKey(cell)) {
            looks.toggleHidden(player, EYES.get(cell));
            draw(player, menu.inventory);
        } else if (cell == EquipmentMenu.WEAR_TAB[0] || cell == EquipmentMenu.WEAR_TAB[1]) {
            wear.open(player);
        } else if (cell >= UNLOCK[0] && !looks.unlocked(player)) {
            unlock(player, menu);
        }
    }

    private void show(Player player, Menu menu, Outcome outcome) {
        if (!outcome.done()) {
            open(player, messages.get("equipment.notice." + outcome.result().name().toLowerCase(Locale.ROOT)), 0);
        } else if (menu.noticedAt >= 0) {
            open(player);
        } else {
            draw(player, menu.inventory);
        }
    }

    /** 처음 누르면 가격을 확인하게 하고, 같은 가격일 때 한 번 더 누르면 결제한다. */
    private void unlock(Player player, Menu menu) {
        if (unlock == null) {
            open(player, messages.get("equipment-look.notice.unavailable"), 0);
            return;
        }
        long price = equipment.config().lookPrice();
        if (menu.confirming != price) {
            open(player, messages.get("equipment-look.notice.confirm", "price", number(price)), price);
            return;
        }
        menu.confirming = 0;
        var id = player.getUniqueId();
        tasks.runSelfConnecting(id, () -> unlock.buy(id, price, System.currentTimeMillis()), result -> {
            if (result.outcome() == CreditTypes.Outcome.INSUFFICIENT) {
                reopen(player, menu, "insufficient");
                return;
            }
            if (result.applied()) {
                plugin.getLogger().info("[장비] 외형 장비창 해금: " + id + " -" + price + "CD");
            }
            if (player.isOnline()) {
                looks.unlock(player);
                messages.send(player, "equipment-look.bought", "balance", number(result.balance()));
                reopen(player, menu, "unlocked");
            }
        }, () -> reopen(player, menu, "unavailable"));
    }

    private void reopen(Player player, Menu menu, String notice) {
        if (player.isOnline() && viewing(player, menu)) {
            open(player, messages.get("equipment-look.notice." + notice), 0);
        }
    }
}
