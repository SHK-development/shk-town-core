package kr.shkworld.shktown.listener.equipment;

import kr.shkworld.shktown.config.equipment.EquipmentConfig;
import kr.shkworld.shktown.core.equipment.EquipSlot;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.listener.OwnNotice;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.equipment.EquipmentItems.Gear;
import kr.shkworld.shktown.service.equipment.EquipmentService;
import kr.shkworld.shktown.service.equipment.EquipmentService.Outcome;
import kr.shkworld.shktown.service.equipment.EquipmentService.Worn;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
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

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 장비창 (상자 화면, 개발자 확정 2026-12-23). 착용 중인 장비를 보여 주기만 하는 화면이다: 칸의 아이템은 표시용 사본이고 모든 클릭을 막는다.
 * 실제 착용·해제는 {@link EquipmentService}가 하고, 칸 번호와 표시용 아이템 ID는 UI/UX와 맞춘 것이다.
 */
public final class EquipmentMenu implements Listener {
    private static final int SIZE = 54;
    static final int[] WEAR_TAB = {9, 10};
    static final int[] LOOK_TAB = {27, 28};
    private static final int[] EFFECTS = {47, 48, 49, 50, 51, 52, 53};
    private static final Map<EquipSlot, Integer> CELLS = new EnumMap<>(EquipSlot.class);
    private static final Map<Integer, EquipSlot> SLOTS = new HashMap<>();

    static {
        cells(11, EquipSlot.HEAD, EquipSlot.OUTER, EquipSlot.LEGS, EquipSlot.FEET);
        cells(12, EquipSlot.TOP, EquipSlot.HANDS, EquipSlot.WAIST, EquipSlot.BACK);
        cells(40, EquipSlot.VEST);
        cells(14, EquipSlot.EYES, EquipSlot.NOSE, EquipSlot.MOUTH);
        cells(16, EquipSlot.NECK, EquipSlot.EARRING, EquipSlot.EAR, EquipSlot.WRIST);
        cells(17, EquipSlot.INDEX, EquipSlot.RING, EquipSlot.BADGE);
    }

    /** 위에서 아래로 한 줄씩. */
    private static void cells(int first, EquipSlot... slots) {
        for (var slot : slots) {
            CELLS.put(slot, first);
            SLOTS.put(first, slot);
            first += 9;
        }
    }

    /** 이 창은 안내를 자기 제목으로 보여 준다 ({@code MenuNotice}가 건너뛴다). */
    public static boolean owns(InventoryHolder holder) {
        return holder instanceof Menu;
    }

    private static final class Menu implements InventoryHolder, OwnNotice {
        private Inventory inventory;
        /** 제목에 실패 이유가 떠 있다 */
        private int noticedAt = -1;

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
    /** 외형 탭을 누르면 여는 화면. 없으면 탭이 동작하지 않는다. */
    private Consumer<Player> looks;

    public EquipmentMenu(JavaPlugin plugin, Messages messages, EquipmentService equipment) {
        this.plugin = plugin;
        this.messages = messages;
        this.equipment = equipment;
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    void looks(Consumer<Player> open) {
        looks = open;
    }

    public void open(Player player) {
        open(player, null);
    }

    /** @param notice 제목에 보일 실패 이유. 창이 열려 있으면 채팅을 읽을 수 없어 제목으로 알린다. 없으면 null */
    private void open(Player player, Component notice) {
        var menu = new Menu();
        menu.noticedAt = notice == null ? -1 : Bukkit.getCurrentTick();
        menu.inventory = plugin.getServer().createInventory(menu, SIZE, notice == null ? messages.get("equipment.title")
                : messages.get("equipment.title-notice", "text", notice));
        draw(player, menu.inventory);
        player.openInventory(menu.inventory);
    }

    private void draw(Player player, Inventory inventory) {
        inventory.clear();
        var worn = equipment.worn(player);
        var unreadable = equipment.unreadable(player);
        CELLS.forEach((slot, cell) -> {
            var piece = worn.stream().filter(other -> other.home() == slot).findFirst().orElse(null);
            if (piece != null) {
                inventory.setItem(cell, worn(piece));
                return;
            }
            var blocker = worn.stream().filter(other -> other.slots().contains(slot)).findFirst().orElse(null);
            if (blocker != null) {
                inventory.setItem(cell, icon("shktown:equip_blocked", Material.GRAY_STAINED_GLASS_PANE,
                        messages.get("equipment.menu-blocked", "item", blocker.item().effectiveName()), List.of()));
            } else if (unreadable.contains(slot)) {
                inventory.setItem(cell, icon("shktown:equip_blocked", Material.BARRIER,
                        messages.get("equipment.menu-unreadable"), List.of()));
            } else {
                inventory.setItem(cell, icon("shktown:equip_slot_" + slot.id(), Material.LIGHT_GRAY_STAINED_GLASS_PANE,
                        messages.get("equipment.menu-empty", "slot", slot.label()), List.of(messages.get("equipment.menu-empty-hint"))));
            }
        });
        for (int number = 1; number <= EquipmentConfig.PRESETS; number++) {
            inventory.setItem(number - 1, preset(player, number));
        }
        for (int cell : WEAR_TAB) {
            inventory.setItem(cell, blank(messages.get("equipment.menu-wear-tab"), List.of()));
        }
        if (looks != null) {
            for (int cell : LOOK_TAB) {
                inventory.setItem(cell, blank(messages.get("equipment.menu-look-tab"), List.of()));
            }
        }
        var effects = equipment.tooltip().each(equipment.buffs(player));
        for (int cell : EFFECTS) {
            inventory.setItem(cell, blank(messages.get("equipment.menu-effects"),
                    effects.isEmpty() ? List.of(messages.get("equipment.none")) : effects));
        }
    }

    /** 첫 줄의 프리셋 번호 (EQUIP-REQ-080). 번호 숫자는 배경에 그려져 있다. */
    private ItemStack preset(Player player, int number) {
        var items = equipment.preset(player, number);
        var lore = new ArrayList<Component>();
        for (var item : items) {
            lore.add(messages.get("equipment.preset-item", "item", item.effectiveName()));
        }
        if (number == equipment.preset(player)) {
            return icon("shktown:preset_cloth_on", Material.LIME_STAINED_GLASS_PANE, messages.get("equipment.preset-now", "number", number), lore);
        }
        if (!equipment.presetOpen(number)) {
            if (!items.isEmpty()) {
                lore.add(messages.get("equipment.preset-take"));
            }
            return icon("shktown:preset_lock", Material.BLACK_STAINED_GLASS_PANE, messages.get("equipment.preset-closed", "number", number), lore);
        }
        var name = messages.get("equipment.preset", "number", number);
        if (items.isEmpty()) {
            return blank(name, List.of(messages.get("equipment.preset-empty"), messages.get("equipment.preset-pick")));
        }
        lore.add(messages.get("equipment.preset-pick"));
        return icon("shktown:preset_cloth", Material.WHITE_STAINED_GLASS_PANE, name, lore);
    }

    private void choose(Player player, Menu menu, int number) {
        var result = equipment.choose(player, number).result();
        var notice = switch (result) {
            case LOCKED -> messages.get("equipment.notice.preset-locked");
            case TAKEN_OUT -> messages.get("equipment.notice.preset-taken-out");
            case NO_SPACE -> messages.get("equipment.notice.no_space");
            case UNREADABLE -> messages.get("equipment.notice.unreadable");
            default -> null;
        };
        if (notice != null || menu.noticedAt >= 0) {
            open(player, notice);
        } else {
            draw(player, menu.inventory);
        }
    }

    /** 착용 중인 아이템의 사본. 원본의 설명 뒤에 안내 한 줄을 붙인다. */
    private ItemStack worn(Worn piece) {
        var icon = piece.item().clone();
        icon.editMeta(meta -> {
            var lore = meta.lore() == null ? new ArrayList<Component>() : new ArrayList<>(meta.lore());
            lore.add(plain(messages.get("equipment.menu-take-off")));
            meta.lore(lore);
        });
        return icon;
    }

    /** 수리, 인첸트 제거, 개조에 실패하면 잃을 수 있는 것. 확률의 숫자를 숨기는 설정에서 쓴다. */
    static Component risk(Messages messages, Gear gear, int loss, boolean ticket) {
        return messages.get(ticket ? "gear-risk.protected" : gear.state().max() > loss ? "gear-risk.wear" : "gear-risk.destroy",
                "lost", loss);
    }

    /** 배경에 그려진 단추 위에 올리는 투명 아이템. */
    public static ItemStack blank(Component name, List<Component> lore) {
        return icon("shktown:equip_blank", Material.PAPER, name, lore);
    }

    /** @param fallback 리소스팩 아이템이 아직 없는 서버에서 대신 보일 재질 */
    public static ItemStack icon(String id, Material fallback, Component name, List<Component> lore) {
        ItemStack item;
        try {
            item = CustomItems.create(id, 1);
        } catch (RuntimeException missing) {
            item = new ItemStack(fallback);
        }
        item.editMeta(meta -> {
            meta.displayName(plain(name));
            meta.lore(lore.stream().map(EquipmentMenu::plain).toList());
        });
        return item;
    }

    public static Component plain(Component text) {
        return text.decoration(TextDecoration.ITALIC, false);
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
            if (!player.isOnline() || player.getOpenInventory().getTopInventory().getHolder() != menu) {
                return;
            }
            Outcome outcome;
            if (own) {
                // 갑옷 칸(36~39)은 이 화면에 보이지 않는다. 소지품 0~35만 받는다.
                var item = cell < 36 ? player.getInventory().getItem(cell) : null;
                if (item == null || item.isEmpty()) {
                    return;
                }
                outcome = equip(player, cell);
            } else if (SLOTS.containsKey(cell)) {
                if (equipment.at(player, SLOTS.get(cell)).isEmpty()) {
                    return;
                }
                outcome = unequip(player, SLOTS.get(cell));
            } else if (cell < EquipmentConfig.PRESETS) {
                choose(player, menu, cell + 1);
                return;
            } else {
                if (looks != null && (cell == LOOK_TAB[0] || cell == LOOK_TAB[1])) {
                    looks.accept(player);
                }
                return;
            }
            if (!outcome.done()) {
                open(player, messages.get("equipment.notice." + outcome.result().name().toLowerCase(Locale.ROOT)));
            } else if (menu.noticedAt >= 0) {
                open(player);
            } else {
                draw(player, menu.inventory);
            }
        });
    }

    /** 소지품 칸의 장비를 착용하고 결과를 알린다. */
    public Outcome equip(Player player, int inventorySlot) {
        var item = player.getInventory().getItem(inventorySlot);
        var name = item == null ? Component.empty() : item.effectiveName();
        return report(player, equipment.equip(player, inventorySlot), "equipment.equipped", name);
    }

    /** 부위의 장비를 벗기고 결과를 알린다. */
    public Outcome unequip(Player player, EquipSlot slot) {
        var name = equipment.at(player, slot).map(worn -> worn.item().effectiveName()).orElse(Component.empty());
        return report(player, equipment.unequip(player, slot), "equipment.taken-off", name);
    }

    private Outcome report(Player player, Outcome outcome, String done, Component item) {
        var key = switch (outcome.result()) {
            case DONE -> done;
            case NOT_EQUIPMENT -> "equipment.not-equipment";
            case BROKEN -> "equipment.broken";
            case BLOCKED -> "equipment.blocked";
            case DUPLICATE -> "equipment.duplicate";
            case EMPTY -> "equipment.nothing-worn";
            case UNREADABLE -> "equipment.unreadable";
            case NO_SPACE -> "equipment.no-space";
            case NOT_LOOK, LOCKED, TAKEN_OUT -> throw new IllegalStateException("착용에 없는 결과입니다: " + outcome.result());
        };
        messages.send(player, key, "item", item, "slots", EquipmentService.labels(outcome.slots()));
        return outcome;
    }
}
