package kr.shkworld.shktown.listener.profile;

import kr.shkworld.shktown.core.equipment.EquipSlot;
import kr.shkworld.shktown.listener.equipment.EquipmentMenu;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.phone.PhoneStorage;
import kr.shkworld.shktown.service.bank.BankTransfers;
import kr.shkworld.shktown.service.equipment.EquipmentService;
import kr.shkworld.shktown.service.phone.PhoneContacts;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 상대 프로필 창 (player-profile.md PROFILE-REQ-002~009). 상대가 입은 장비를 보여 주고 거래, 송금, 연락처 추가로 잇는다. 돈, 직업,
 * 라이센스는 보여 주지 않는다. 결과는 창 제목에 보인다. 칸 배치는 리소스팩 배경 gui/profile과 같아야 한다.
 */
public final class ProfileMenu implements Listener {
    private static final int SIZE = 54;
    private static final int HEAD = 4;
    private static final int CONTACT_ICON = 52;
    private static final Map<EquipSlot, Integer> CELLS = new EnumMap<>(EquipSlot.class);

    static {
        cells(11, EquipSlot.HEAD, EquipSlot.OUTER, EquipSlot.LEGS, EquipSlot.FEET);
        cells(12, EquipSlot.TOP, EquipSlot.HANDS, EquipSlot.WAIST, EquipSlot.BACK);
        cells(14, EquipSlot.EYES, EquipSlot.NOSE, EquipSlot.MOUTH);
        cells(16, EquipSlot.NECK, EquipSlot.EARRING, EquipSlot.EAR, EquipSlot.WRIST);
        cells(17, EquipSlot.INDEX, EquipSlot.RING, EquipSlot.BADGE);
        CELLS.put(EquipSlot.VEST, 40);
    }

    private static void cells(int first, EquipSlot... slots) {
        for (var slot : slots) {
            CELLS.put(slot, first);
            first += 9;
        }
    }

    private enum Button {
        TRADE(45), TRANSFER(48), CONTACT(51);

        private final int first;

        Button(int first) {
            this.first = first;
        }

        private static Button at(int cell) {
            for (var button : values()) {
                if (cell >= button.first && cell < button.first + 3) {
                    return button;
                }
            }
            return null;
        }
    }

    /** 이 창은 안내를 자기 제목으로 보여 준다 ({@code MenuNotice}가 건너뛴다). */
    public static boolean owns(InventoryHolder holder) {
        return holder instanceof Menu;
    }

    private static final class Menu implements InventoryHolder {
        private final UUID target;
        private Inventory inventory;
        /** 이미 연락처에 있는 사람인가 */
        private boolean known;

        private Menu(UUID target, boolean known) {
            this.target = target;
            this.known = known;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final JavaPlugin plugin;
    private final Messages messages;
    private final EquipmentService equipment;
    private final TradeRequests trades;
    /** 송금을 쓸 수 없으면 null */
    private final BankTransfers transfers;
    /** 연락처를 쓸 수 없으면 null */
    private final PhoneContacts contacts;
    private double range;

    public ProfileMenu(JavaPlugin plugin, Messages messages, EquipmentService equipment, TradeRequests trades, BankTransfers transfers,
                       PhoneContacts contacts, double range) {
        this.plugin = plugin;
        this.messages = messages;
        this.equipment = equipment;
        this.trades = trades;
        this.transfers = transfers;
        this.contacts = contacts;
        this.range = range;
    }

    public void range(double next) {
        range = next;
    }

    public double range() {
        return range;
    }

    /** 이만큼 가까이 있는가. */
    public boolean near(Player player, Player target) {
        return player.getWorld().equals(target.getWorld()) && player.getLocation().distance(target.getLocation()) <= range;
    }

    /** 이미 이 사람의 프로필을 보고 있으면 다시 열지 않는다. */
    public void open(Player player, Player target) {
        if (player.getOpenInventory().getTopInventory().getHolder(false) instanceof Menu now && now.target.equals(target.getUniqueId())) {
            return;
        }
        var menu = show(player, target, messages.get("profile.title", "name", target.getName()), false);
        if (contacts != null) {
            contacts.known(player, target.getUniqueId(), known -> {
                if (known && viewing(player, menu)) {
                    menu.known = true;
                    drawContact(menu);
                }
            });
        }
    }

    private Menu show(Player player, Player target, Component title, boolean known) {
        var menu = new Menu(target.getUniqueId(), known);
        menu.inventory = plugin.getServer().createInventory(menu, SIZE, title);
        draw(target, menu);
        player.openInventory(menu.inventory);
        return menu;
    }

    private void draw(Player target, Menu menu) {
        var inventory = menu.inventory;
        inventory.setItem(HEAD, head(target));
        var worn = equipment.worn(target);
        CELLS.forEach((slot, cell) -> {
            var piece = worn.stream().filter(other -> other.slots().contains(slot)).findFirst().orElse(null);
            if (piece == null) {
                inventory.setItem(cell, EquipmentMenu.icon("shktown:equip_slot_" + slot.id(), Material.LIGHT_GRAY_STAINED_GLASS_PANE,
                        messages.get("equipment.menu-empty", "slot", slot.label()), List.of()));
            } else if (piece.home() == slot) {
                inventory.setItem(cell, piece.item().clone());
            } else {
                inventory.setItem(cell, EquipmentMenu.icon("shktown:equip_blocked", Material.GRAY_STAINED_GLASS_PANE,
                        messages.get("equipment.menu-blocked", "item", piece.item().effectiveName()), List.of()));
            }
        });
        button(inventory, Button.TRADE, "profile.trade");
        button(inventory, Button.TRANSFER, "profile.transfer");
        drawContact(menu);
    }

    private void drawContact(Menu menu) {
        button(menu.inventory, Button.CONTACT, menu.known ? "profile.contact-known" : "profile.contact");
        if (menu.known) {
            menu.inventory.setItem(CONTACT_ICON, EquipmentMenu.icon("shktown:profile_contact_done", Material.LIME_DYE,
                    messages.get("profile.contact-known"), List.of()));
        }
    }

    private void button(Inventory inventory, Button button, String key) {
        for (int cell = button.first; cell < button.first + 3; cell++) {
            inventory.setItem(cell, EquipmentMenu.blank(messages.get(key), List.of()));
        }
    }

    private static ItemStack head(Player target) {
        var head = new ItemStack(Material.PLAYER_HEAD);
        head.editMeta(SkullMeta.class, meta -> {
            meta.setPlayerProfile(target.getPlayerProfile());
            meta.displayName(EquipmentMenu.plain(Component.text(target.getName())));
        });
        return head;
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder(false) instanceof Menu) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder(false) instanceof Menu menu)) {
            return;
        }
        event.setCancelled(true);
        var button = event.getClickedInventory() == menu.inventory && (event.isLeftClick() || event.isRightClick())
                ? Button.at(event.getSlot()) : null;
        if (button == null || !(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        // 이벤트 안에서는 창을 바꾸지 않는다. 화면이 그대로일 때만 처리한다.
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (player.isOnline() && viewing(player, menu)) {
                clicked(player, menu, button);
            }
        });
    }

    private static boolean viewing(Player player, Menu menu) {
        return player.getOpenInventory().getTopInventory().getHolder(false) == menu;
    }

    private void clicked(Player player, Menu menu, Button button) {
        var target = plugin.getServer().getPlayer(menu.target);
        if (target == null) {
            // 나간 사람의 장비는 다시 읽을 수 없으므로 보던 칸을 그대로 둔 채 제목만 바꾼다
            retitle(player, menu, false, "profile.notice.offline");
        } else if (!near(player, target)) {
            retitle(player, menu, false, "profile.notice.far");
        } else {
            switch (button) {
                case TRADE -> trade(player, menu, target);
                case TRANSFER -> transfer(player, menu, target);
                case CONTACT -> contact(player, menu, target);
            }
        }
    }

    private void trade(Player player, Menu menu, Player target) {
        boolean sent = trades.send(player, target);
        if (viewing(player, menu)) { // 상대가 먼저 신청했으면 거래 창이 바로 열린다
            retitle(player, menu, sent, sent ? "profile.notice.trade-sent" : "profile.notice.trade-refused");
        }
    }

    private void transfer(Player player, Menu menu, Player target) {
        if (transfers == null || !transfers.open(player, target)) {
            retitle(player, menu, false, "profile.notice.transfer-unavailable");
        }
    }

    private void contact(Player player, Menu menu, Player target) {
        if (contacts == null) {
            retitle(player, menu, false, "profile.notice.contact-unavailable");
            return;
        }
        contacts.add(player, target.getUniqueId(), result -> {
            if (!viewing(player, menu)) {
                return;
            }
            menu.known = result == PhoneStorage.Add.ADDED || result == PhoneStorage.Add.ALREADY;
            switch (result) {
                case ADDED -> retitle(player, menu, true, "profile.notice.contact-added");
                case ALREADY -> retitle(player, menu, true, "profile.notice.contact-already");
                case FULL -> retitle(player, menu, false, "profile.notice.contact-full");
                case BLOCKED -> retitle(player, menu, false, "profile.notice.contact-blocked");
            }
        }, () -> {
            if (viewing(player, menu)) {
                retitle(player, menu, false, "profile.notice.contact-unavailable");
            }
        });
    }

    /** 결과를 제목에 보인다. 상대가 있으면 장비와 단추도 새로 그린다. */
    private void retitle(Player player, Menu menu, boolean good, String key) {
        var title = messages.get(good ? "profile.title-done" : "profile.title-failed", "text", messages.get(key));
        var target = plugin.getServer().getPlayer(menu.target);
        if (target != null) {
            show(player, target, title, menu.known);
            return;
        }
        var next = new Menu(menu.target, menu.known);
        next.inventory = plugin.getServer().createInventory(next, SIZE, title);
        next.inventory.setContents(menu.inventory.getContents());
        player.openInventory(next.inventory);
    }
}
