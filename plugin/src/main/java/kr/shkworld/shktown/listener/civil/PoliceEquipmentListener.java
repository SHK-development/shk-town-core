package kr.shkworld.shktown.listener.civil;

import kr.shkworld.shktown.config.location.Locations;
import kr.shkworld.shktown.core.civil.PoliceRules;
import kr.shkworld.shktown.core.civil.PoliceRules.Place;
import kr.shkworld.shktown.core.civil.PoliceRules.Verdict;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.civil.CivilService;
import org.bukkit.Location;
import kr.shkworld.shktown.listener.storage.VirtualStorage;
import org.bukkit.block.Chest;
import org.bukkit.block.DoubleChest;
import org.bukkit.entity.Entity;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.BlockInventoryHolder;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * 경찰 장비 보관 제한 (CIVIL-REQ-027): 장비는 경찰 무기고에만 보관한다. 무기고가 아닌 보관 공간에 넣는 이동은 취소하고 그
 * 플레이어를 서버에서 내보낸다. 판정은 {@link PoliceRules.Equipment#check}가 하고, 여기서는 이벤트를 "어떤 아이템이 어떤
 * 인벤토리로 가는가"로 바꾼다. 장비 ID 목록({@code police.equipment.items})이 비어 있으면 아무것도 하지 않는다 (장비·무기고 기획 전).
 *
 * <p>보관 공간은 블록·큰 상자·엔티티(상자 수레 등)의 인벤토리, 엔더 상자, 가상 보관함({@link VirtualStorage})이다. 메뉴 GUI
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
    private final PoliceRules rules;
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

    public void enable() {
        var unknown = rules.equipment().unknownArmories(locations.registry());
        if (!unknown.isEmpty()) {
            plugin.getLogger().warning("[경찰] police.equipment.armories의 위치 키가 locations.yml에 없습니다: " + unknown);
        }
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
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
        return isStorageHolder(inventory.getHolder());
    }

    /** 플레이어를 홀더로 둔 창은 다른 플러그인의 메뉴일 수 있어 엔티티에서 뺀다 (엔더 상자는 종류로 따로 본다). */
    static boolean isStorageHolder(InventoryHolder holder) {
        return holder instanceof BlockInventoryHolder || holder instanceof DoubleChest || holder instanceof VirtualStorage
                || (holder instanceof Entity && !(holder instanceof HumanEntity));
    }

    /** 큰 상자는 두 칸의 위치를 모두 본다 (인벤토리 위치가 두 칸의 가운데라 어느 쪽 블록도 아닐 수 있다). */
    private static List<Location> locations(Inventory inventory) {
        if (inventory.getHolder() instanceof DoubleChest chest) {
            var result = doubleChestLocations(chest.getLeftSide(), chest.getRightSide());
            if (result.isEmpty()) {
                result.add(chest.getLocation());
            }
            return result;
        }
        return java.util.Collections.singletonList(inventory.getLocation());
    }

    /** {@code DoubleChest.getLeftSide()/getRightSide()}는 인벤토리가 아니라 상자 블록 상태({@link Chest}) 홀더를 돌려준다 (QA D-P2). */
    static List<Location> doubleChestLocations(InventoryHolder left, InventoryHolder right) {
        var result = new ArrayList<Location>(2);
        if (left instanceof Chest chest) {
            result.add(chest.getLocation());
        }
        if (right instanceof Chest chest) {
            result.add(chest.getLocation());
        }
        return result;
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
        var top = event.getView().getTopInventory();
        boolean clickedTop = event.getRawSlot() >= 0 && event.getRawSlot() < top.getSize();
        Verdict verdict = Verdict.ALLOW;
        if (clickedTop) {
            // 커서를 올려놓기, 핫바 숫자키·보조 손 교체로 윗 칸에 넣기
            verdict = verdict(player, top, event.getCursor());
            if (event.getClick() == ClickType.NUMBER_KEY && event.getHotbarButton() >= 0) {
                verdict = worse(verdict, verdict(player, top, player.getInventory().getItem(event.getHotbarButton())));
            }
            if (event.getClick() == ClickType.SWAP_OFFHAND) {
                verdict = worse(verdict, verdict(player, top, player.getInventory().getItemInOffHand()));
            }
            if (!PLAIN.contains(top.getType())) {
                verdict = noKick(verdict); // 칸마다 받는 아이템이 정해진 창: 실제로 들어가는지 알 수 없다
            }
        } else if (event.isShiftClick()) {
            var item = event.getCurrentItem(); // 아래 칸에서 Shift+클릭으로 윗 칸에 보냄
            if (item != null && !item.getType().isAir()) {
                verdict = verdict(player, top, item);
                if (!PLAIN.contains(top.getType())) {
                    verdict = noKick(verdict);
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
            apply(player, PLAIN.contains(top.getType()) ? verdict : noKick(verdict), event);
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

    static Verdict noKick(Verdict verdict) {
        return verdict == Verdict.CANCEL_AND_KICK ? Verdict.CANCEL : verdict;
    }

    private static Verdict worse(Verdict a, Verdict b) {
        return a.ordinal() >= b.ordinal() ? a : b;
    }
}
