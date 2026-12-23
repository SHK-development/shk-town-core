package kr.shkworld.shktown.listener.civil;

import kr.shkworld.shktown.config.location.Locations;
import kr.shkworld.shktown.core.civil.PoliceRules;
import kr.shkworld.shktown.core.civil.PoliceRules.Place;
import kr.shkworld.shktown.core.civil.PoliceRules.Verdict;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.civil.CivilService;
import org.bukkit.Location;
import org.bukkit.block.DecoratedPot;
import org.bukkit.block.DoubleChest;
import org.bukkit.block.Shelf;
import org.bukkit.entity.Allay;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * 경찰 장비 보관 제한 (CIVIL-REQ-027): 장비는 경찰 무기고에만 보관한다. 무기고가 아닌 보관 공간에 넣는 이동은 취소하고 그
 * 플레이어를 서버에서 내보낸다. 판정은 {@link PoliceRules.Equipment#check}가 하고, 여기서는 이벤트를 "어떤 아이템이 어떤
 * 인벤토리로 가는가"로 바꾼다. 장비 ID 목록({@code police.equipment.items})이 비어 있으면 이동을 막지 않는다.
 * 무기고({@code police.equipment.armories})는 근무 중인 경찰과 청장만 연다. 액자, 갑옷 거치대, 알레이처럼 창 없이 맡기는 곳도 막는다:
 * 경찰 기획서의 "경찰 직업 외부로 장비가 유출되는 것을 방지한다"에 따른 것이고, 플레이어 거래는 {@code AxTradeGuard}가 막는다.
 *
 * <p>보관 공간은 블록·큰 상자·엔티티(상자 수레 등)의 인벤토리, 엔더 상자, 가상 보관함({@code VirtualStorage})이다. 메뉴 GUI
 * (설정·휴대폰·상점 등, 홀더가 이 중 무엇도 아닌 창)는 넣은 아이템이 남지 않으므로 판정하지 않는다. 칸 구성이 정해진 창(화로 등)이나
 * 받을 자리가 없는 Shift+클릭처럼 실제로 옮겨지는지 알 수 없는 조작은 취소만 하고 퇴장시키지 않는다 (QA D-P1).
 *
 * <p>이 규칙은 본인 인벤토리와 임시 조작 창({@code CARRY})은 막지 않는다. 퇴근 때 장비를 회수하는 것은 공무직 근무 규칙
 * ({@code off-duty-items})이 한다. 우회 권한은 아이템 안전 규칙과 같은 {@code shktown.item.bypass}(운영진 점검용)다.
 */
public final class PoliceEquipmentListener implements Listener {
    private static final String BYPASS = "shktown.item.bypass";
    /** 본인이 지니는 것과 같은 창: 창을 닫으면 아이템이 인벤토리로 돌아온다. 엔더 상자는 보관 공간이라 넣지 않는다. */
    private static final Set<InventoryType> CARRY = EnumSet.of(InventoryType.CRAFTING, InventoryType.PLAYER,
            InventoryType.WORKBENCH, InventoryType.ANVIL, InventoryType.SMITHING, InventoryType.STONECUTTER,
            InventoryType.GRINDSTONE, InventoryType.ENCHANTING, InventoryType.LOOM, InventoryType.CARTOGRAPHY,
            InventoryType.CREATIVE);
    /** 아무 칸에나 넣을 수 있는 보관 창: 넣으면 그대로 남는 것이 확실하다. */
    private static final Set<InventoryType> PLAIN = EnumSet.of(InventoryType.CHEST, InventoryType.BARREL,
            InventoryType.SHULKER_BOX, InventoryType.ENDER_CHEST, InventoryType.HOPPER, InventoryType.DISPENSER,
            InventoryType.DROPPER);

    private final JavaPlugin plugin;
    private final CivilService civil;
    private volatile PoliceRules rules;
    private final Locations locations;
    private final Messages messages;

    public PoliceEquipmentListener(JavaPlugin plugin, CivilService civil, PoliceRules rules, Locations locations,
                                   Messages messages) {
        this.plugin = plugin;
        this.civil = civil;
        this.rules = rules;
        this.locations = locations;
        this.messages = messages;
    }

    public void reload(PoliceRules next) {
        rules = next;
        warnUnknownArmories();
    }

    public void enable() {
        warnUnknownArmories();
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        civil.onDutyEnd(id -> {
            var player = plugin.getServer().getPlayer(id);
            if (player != null && !mayOpen(player) && classify(player.getOpenInventory().getTopInventory()) == Place.ARMORY) {
                player.closeInventory();
            }
        });
    }

    private boolean mayOpen(Player player) {
        return civil.working(player, rules.agency()) || player.hasPermission(BYPASS);
    }

    /** 무기고는 근무 중인 경찰과 청장만 연다. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        if (event.getPlayer() instanceof Player player && !mayOpen(player) && classify(event.getInventory()) == Place.ARMORY) {
            event.setCancelled(true);
            messages.send(player, "civil.equipment.armory-closed");
        }
    }

    /** 창을 열지 않고 아이템을 맡기는 곳: 액자, 갑옷 거치대, 알레이. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntity(PlayerInteractEntityEvent event) {
        if (event.getRightClicked() instanceof ItemFrame || event.getRightClicked() instanceof Allay) {
            refuseHeld(event.getPlayer(), event, event.getPlayer().getInventory().getItem(event.getHand()));
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onArmorStand(PlayerArmorStandManipulateEvent event) {
        refuseHeld(event.getPlayer(), event, event.getPlayerItem());
    }

    /** 창을 열지 않고 아이템을 넣는 블록: 장식된 도자기, 선반(핫바 전체를 바꿀 수 있다). */
    @EventHandler(priority = EventPriority.HIGH)
    public void onBlock(PlayerInteractEvent event) {
        if (idle() || event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getClickedBlock() == null) {
            return;
        }
        var state = event.getClickedBlock().getState(false);
        if (state instanceof DecoratedPot) {
            refuseHeld(event.getPlayer(), event, event.getItem());
        } else if (state instanceof Shelf) {
            var hotbar = new ItemStack[9];
            for (int slot = 0; slot < hotbar.length; slot++) {
                hotbar[slot] = event.getPlayer().getInventory().getItem(slot);
            }
            refuseHeld(event.getPlayer(), event, hotbar);
            refuseHeld(event.getPlayer(), event, event.getItem());
        }
    }

    private void refuseHeld(Player player, org.bukkit.event.Cancellable event, ItemStack... items) {
        if (!player.hasPermission(BYPASS) && java.util.Arrays.stream(items).anyMatch(this::equipment)) {
            apply(player, Verdict.CANCEL, event);
        }
    }

    private void warnUnknownArmories() {
        var unknown = rules.equipment().unknownArmories(locations.registry());
        if (!unknown.isEmpty()) {
            plugin.getLogger().warning("[경찰] police.equipment.armories의 위치 키가 locations.yml에 없습니다: " + unknown);
        }
    }

    private boolean idle() {
        return rules.equipment().items().isEmpty();
    }

    /** 보관 공간이 아니면(메뉴 GUI 등) {@code null}. */
    private Place classify(Inventory inventory) {
        if (CARRY.contains(inventory.getType())) {
            return Place.CARRY;
        }
        if (!isStorage(inventory)) {
            return null;
        }
        var registry = locations.registry();
        for (var location : locations(inventory)) {
            if (location != null && location.getWorld() != null && rules.equipment().isArmory(registry,
                    location.getWorld().getName(), location.getBlockX(), location.getBlockY(), location.getBlockZ())) {
                return Place.ARMORY;
            }
        }
        return Place.STORAGE;
    }

    static boolean isStorage(Inventory inventory) {
        if (inventory.getType() == InventoryType.ENDER_CHEST) {
            return true;
        }
        return PoliceStorageRules.isStorageHolder(inventory.getHolder());
    }

    /** 큰 상자는 두 칸의 위치를 모두 본다 (인벤토리 위치가 두 칸의 가운데라 어느 쪽 블록도 아닐 수 있다). */
    private static List<Location> locations(Inventory inventory) {
        if (inventory.getHolder() instanceof DoubleChest chest) {
            var result = PoliceStorageRules.doubleChestLocations(chest.getLeftSide(), chest.getRightSide());
            if (result.isEmpty()) {
                result.add(chest.getLocation());
            }
            return result;
        }
        return java.util.Collections.singletonList(inventory.getLocation());
    }

    /** {@code item}을 Shift+클릭으로 보낼 때 {@code inventory}에 받을 자리가 있는가. */
    static boolean hasRoom(Inventory inventory, ItemStack item) {
        for (var slot : inventory.getStorageContents()) {
            if (slot == null || slot.getType().isAir()
                    || (slot.isSimilar(item) && slot.getAmount() < slot.getMaxStackSize())) {
                return true;
            }
        }
        return false;
    }

    private boolean equipment(ItemStack item) {
        return item != null && !item.getType().isAir() && rules.equipment().isEquipment(CustomItems.id(item));
    }

    private boolean chief(Player player) {
        return civil.session(player.getUniqueId()).filter(s -> s.agency().id().equals(rules.agency()) && s.head()).isPresent();
    }

    /** {@code items}를 {@code destination}에 두면 안 되는가 (가장 무거운 판정). */
    private Verdict verdict(Player player, Inventory destination, ItemStack... items) {
        var worst = Verdict.ALLOW;
        Place place = null;
        for (var item : items) {
            var id = CustomItems.id(item);
            if (!rules.equipment().isEquipment(id)) {
                continue;
            }
            if (place == null) {
                place = classify(destination);
                if (place == null) {
                    return Verdict.ALLOW;
                }
            }
            var verdict = rules.equipment().check(id, place, chief(player));
            if (verdict.ordinal() > worst.ordinal()) {
                worst = verdict;
            }
        }
        return worst;
    }

    private void apply(Player player, Verdict verdict, org.bukkit.event.Cancellable event) {
        if (verdict == Verdict.ALLOW) {
            return;
        }
        event.setCancelled(true);
        if (verdict == Verdict.CANCEL_AND_KICK) {
            plugin.getLogger().info("[경찰] 장비 보관 제한 위반으로 퇴장: " + player.getName());
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (player.isOnline()) {
                    player.kick(messages.get("civil.equipment.kicked"));
                }
            });
        } else {
            player.sendActionBar(messages.get("civil.equipment.blocked"));
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (idle() || !(event.getWhoClicked() instanceof Player player) || player.hasPermission(BYPASS)) {
            return;
        }
        // 묶음 주머니에 넣어 보관 제한·퇴근 회수를 피하지 못하게 한다 (어느 창이든, QA 참고). 옮겨진 것은 없으니 추방하지 않는다.
        if ((equipment(event.getCursor()) && PoliceStorageRules.isBundle(event.getCurrentItem()))
                || (equipment(event.getCurrentItem()) && PoliceStorageRules.isBundle(event.getCursor()))) {
            apply(player, Verdict.CANCEL, event);
            return;
        }
        var top = event.getView().getTopInventory();
        boolean clickedTop = event.getRawSlot() >= 0 && event.getRawSlot() < top.getSize();
        Verdict verdict = Verdict.ALLOW;
        if (clickedTop) {
            // 실제로 윗 칸에 넣는 동작만 본다: 커서 올려놓기(묶음 주머니 안으로 포함), 핫바 숫자키·보조 손 교체.
            // Q·휠클릭처럼 아무것도 옮기지 않는 동작은 판정하지 않는다 (QA D-P1 잔여).
            if (PoliceStorageRules.placesCursor(event.getAction())) {
                verdict = verdict(player, top, event.getCursor());
            } else if (PoliceStorageRules.swapsHotbar(event.getAction())) {
                if (event.getClick() == ClickType.NUMBER_KEY && event.getHotbarButton() >= 0) {
                    verdict = verdict(player, top, player.getInventory().getItem(event.getHotbarButton()));
                }
                if (event.getClick() == ClickType.SWAP_OFFHAND) {
                    verdict = worse(verdict, verdict(player, top, player.getInventory().getItemInOffHand()));
                }
            }
            if (!PLAIN.contains(top.getType())) {
                verdict = PoliceStorageRules.noKick(verdict); // 칸마다 받는 아이템이 정해진 창: 실제로 들어가는지 알 수 없다
            }
        } else if (event.isShiftClick()) {
            var item = event.getCurrentItem(); // 아래 칸에서 Shift+클릭으로 윗 칸에 보냄
            if (item != null && !item.getType().isAir()) {
                verdict = verdict(player, top, item);
                if (!PLAIN.contains(top.getType())) {
                    verdict = PoliceStorageRules.noKick(verdict);
                } else if (!hasRoom(top, item)) {
                    verdict = Verdict.ALLOW; // 받을 자리가 없으면 아무것도 옮겨지지 않는다
                }
            }
        }
        apply(player, verdict, event);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        if (idle() || !(event.getWhoClicked() instanceof Player player) || player.hasPermission(BYPASS)) {
            return;
        }
        var top = event.getView().getTopInventory();
        if (event.getRawSlots().stream().anyMatch(slot -> slot < top.getSize())) {
            var verdict = verdict(player, top, event.getOldCursor());
            apply(player, PLAIN.contains(top.getType()) ? verdict : PoliceStorageRules.noKick(verdict), event);
        }
    }

    /** 호퍼·드로퍼·상자 수레 등 자동 이동: 무기고 밖의 보관 공간으로는 옮겨지지 않는다 (사람이 없어 퇴장 대상은 없다). */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMove(InventoryMoveItemEvent event) {
        if (idle() || !rules.equipment().isEquipment(CustomItems.id(event.getItem()))) {
            return;
        }
        var place = classify(event.getDestination());
        if (place != null && rules.equipment().check(CustomItems.id(event.getItem()), place, false) != Verdict.ALLOW) {
            event.setCancelled(true);
        }
    }

    private static Verdict worse(Verdict a, Verdict b) {
        return a.ordinal() >= b.ordinal() ? a : b;
    }
}
