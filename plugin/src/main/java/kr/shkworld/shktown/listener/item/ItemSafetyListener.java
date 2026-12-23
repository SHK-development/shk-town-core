package kr.shkworld.shktown.listener.item;

import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.item.Untradable;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.entity.ItemFrame;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 아이템 안전 규칙 (S13 확정 정책).
 * ① 플레이어의 자발적 투척(Q·Ctrl+Q·창 밖 클릭)은 전면 금지한다. 가방에 되돌릴 자리가 없는 물건만 본인 것으로 떨어뜨린다. 시스템 드롭(Core 초과분, 몹 드롭 등)은 이벤트를 거치지 않아 허용된다.
 * ② 거래 불가 아이템은 일반 상자·통·호퍼 등 플레이어 간 전달이 가능한 곳에 넣을 수 없다. 본인 전용 보관 공간은
 *    {@link Untradable#registerSafeStorage}로 등록하면 허용한다. 우회 권한 shktown.item.bypass는 운영진 점검용이다.
 * ③ 본인 인벤토리 전용 아이템({@link Untradable#ownInventoryOnly}, 의료청 [의료])은 본인 전용 창고·엔더창고·작업대 등
 *    어떤 위쪽 창에도 넣을 수 없고 본인 기본 인벤토리·장비 칸에서만 옮긴다.
 */
public final class ItemSafetyListener implements Listener {
    /** 본인 전용이거나 임시 조작 창이라 다른 플레이어에게 전달되지 않는 인벤토리 종류. */
    private static final Set<InventoryType> PERSONAL = EnumSet.of(InventoryType.CRAFTING, InventoryType.PLAYER,
            InventoryType.ENDER_CHEST, InventoryType.WORKBENCH, InventoryType.ANVIL, InventoryType.SMITHING,
            InventoryType.STONECUTTER, InventoryType.GRINDSTONE, InventoryType.ENCHANTING, InventoryType.LOOM,
            InventoryType.CARTOGRAPHY, InventoryType.CREATIVE);
    /** 본인 인벤토리 전용 아이템이 들어갈 수 있는 위쪽 창: 플레이어 자신의 인벤토리 화면뿐이다. */
    private static final Set<InventoryType> OWN = EnumSet.of(InventoryType.CRAFTING, InventoryType.PLAYER,
            InventoryType.CREATIVE);
    private static final String BYPASS = "shktown.item.bypass";

    private final Messages messages;
    private final List<Predicate<ItemStack>> keptInBag = new ArrayList<>();
    private boolean blockDrop;
    private boolean blockTransfer;

    public ItemSafetyListener(Messages messages, boolean blockDrop, boolean blockTransfer) {
        this.messages = messages;
        reload(blockDrop, blockTransfer);
    }

    /** 다시 읽기(/shktown reload config). */
    public void reload(boolean blockDrop, boolean blockTransfer) {
        this.blockDrop = blockDrop;
        this.blockTransfer = blockTransfer;
    }

    // ---------- ① 자발적 투척 금지 ----------

    /** 가방이 가득 차도 바닥에 떨어뜨리지 않을 물건을 등록한다: 휴대폰, 체포하면 압수할 도난품, 퇴근하면 회수할 물품. */
    public void keepInBag(Predicate<ItemStack> items) {
        keptInBag.add(items);
    }

    private boolean staysInBag(ItemStack item) {
        return keptInBag.stream().anyMatch(items -> items.test(item));
    }

    /**
     * 가득 찬 가방에서 넘친 {@code item} 대신 바닥에 떨어뜨릴 물건. 가방에 남아야 하는 물건이면 뒤쪽 칸의 일반 물건 한 묶음과
     * 자리를 바꾸고 그 묶음을 돌려준다. 바꿀 것이 없으면 {@code item} 그대로다.
     */
    private ItemStack overflow(Player player, ItemStack item) {
        if (!staysInBag(item)) {
            return item;
        }
        var inventory = player.getInventory();
        for (int slot = inventory.getStorageContents().length - 1; slot >= 0; slot--) {
            var other = inventory.getItem(slot);
            if (other != null && !other.isEmpty() && !staysInBag(other)) {
                inventory.setItem(slot, item);
                return other;
            }
        }
        return item;
    }

    /**
     * 커서와 본인 작업 칸(2x2)의 물건을 가방으로 옮기고, 자리가 없으면 본인만 줍게 떨어뜨린다. 서버는 나가는 사람의 작업 칸을 저장이
     * 끝난 뒤에 비우므로, 그대로 두면 가방에 돌아간 물건은 없어지고 {@link #overflow}로 바꾼 물건은 두 개가 된다.
     */
    public void putAway(Player player) {
        var held = new ArrayList<ItemStack>();
        held.add(player.getItemOnCursor());
        player.setItemOnCursor(null);
        if (player.getOpenInventory().getTopInventory() instanceof CraftingInventory grid && grid.getType() == InventoryType.CRAFTING) {
            held.addAll(Arrays.asList(grid.getMatrix()));
            grid.setMatrix(new ItemStack[grid.getMatrix().length]);
        }
        for (var item : held) {
            if (item == null || item.isEmpty()) {
                continue;
            }
            if (CustomItems.canReceive(player, item)) {
                CustomItems.give(player, item);
            } else {
                player.getWorld().dropItem(player.getEyeLocation(), overflow(player, item), drop -> drop.setOwner(player.getUniqueId()));
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onQuit(PlayerQuitEvent event) {
        putAway(event.getPlayer());
    }

    /**
     * 막으면 서버가 물건을 가방에 되돌리는데, 자리가 없으면 그대로 없앤다(가득 찬 가방으로 커서에 물건을 든 채 창을 닫을 때).
     * 그때는 다른 기능이 막았더라도 바닥에 떨어뜨리고 본인만 줍게 한다. {@link #keepInBag}으로 등록한 물건이면 가방에 넣고 일반
     * 물건을 대신 떨어뜨린다.
     */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDrop(PlayerDropItemEvent event) {
        var player = event.getPlayer();
        var drop = event.getItemDrop();
        var item = drop.getItemStack();
        boolean full = !CustomItems.canReceive(player, item);
        boolean refused = event.isCancelled();
        if (!refused && (!blockDrop || player.hasPermission(BYPASS)) && !(full && staysInBag(item))) {
            return;
        }
        if (full) {
            drop.setItemStack(overflow(player, item));
            event.setCancelled(false);
            drop.setOwner(player.getUniqueId());
            player.sendActionBar(messages.get("item.dropped-no-room"));
        } else if (!refused) {
            event.setCancelled(true);
            player.sendActionBar(messages.get("item.drop-blocked"));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onClickDrop(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (blockDrop && !player.hasPermission(BYPASS) && dropsItem(event.getAction(), event.getCursor(), event.getCurrentItem())) {
            event.setCancelled(true);
            player.sendActionBar(messages.get("item.drop-blocked"));
        }
    }

    /**
     * 실제로 아이템이 떨어지는 클릭인지 (CORE-10). 빈 커서로 바깥을 누르거나 빈 칸에서 Q를 누르는 것은 아무것도 버리지 않으므로 막지 않는다.
     * 바깥 클릭·Q·Ctrl+Q는 서버가 DROP_* 동작으로 분류하고, 버릴 것이 없으면 NOTHING이 된다.
     */
    static boolean dropsItem(InventoryAction action, ItemStack cursor, ItemStack current) {
        return switch (action) {
            case DROP_ALL_CURSOR, DROP_ONE_CURSOR -> cursor != null && !cursor.getType().isAir() && cursor.getAmount() > 0;
            case DROP_ALL_SLOT, DROP_ONE_SLOT -> current != null && !current.getType().isAir() && current.getAmount() > 0;
            default -> false;
        };
    }

    // ---------- ② 거래 불가 아이템 전달 차단 ----------

    private static boolean foreign(Inventory inventory) {
        return inventory != null && !PERSONAL.contains(inventory.getType()) && !Untradable.allowsStorage(inventory);
    }

    /** {@code item}을 {@code inventory}에 넣으면 안 되는가. */
    static boolean refuses(Inventory inventory, ItemStack item) {
        if (inventory == null) {
            return false;
        }
        if (Untradable.ownInventoryOnly(item)) {
            return !OWN.contains(inventory.getType());
        }
        return Untradable.is(item) && foreign(inventory);
    }

    private static boolean isBundle(ItemStack item) {
        return item != null && item.getType().name().endsWith("BUNDLE");
    }

    private void deny(Player player) {
        player.sendActionBar(messages.get("item.untradable-blocked"));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!blockTransfer || !(event.getWhoClicked() instanceof Player player) || player.hasPermission(BYPASS)) {
            return;
        }
        // 가방(Bundle)에 넣어 상자·거래로 우회 전달하는 것을 막는다 (인벤토리 종류와 무관).
        if ((Untradable.is(event.getCursor()) && isBundle(event.getCurrentItem()))
                || (Untradable.is(event.getCurrentItem()) && isBundle(event.getCursor()))) {
            event.setCancelled(true);
            deny(player);
            return;
        }
        var top = event.getView().getTopInventory();
        boolean clickedTop = event.getRawSlot() >= 0 && event.getRawSlot() < top.getSize();
        boolean moves = false;
        if (clickedTop) {
            // 커서를 올려놓기, 핫바 숫자키·보조 손 교체로 윗 칸에 넣기
            moves = refuses(top, event.getCursor());
            if (event.getClick() == ClickType.NUMBER_KEY && event.getHotbarButton() >= 0) {
                moves |= refuses(top, player.getInventory().getItem(event.getHotbarButton()));
            }
            if (event.getClick() == ClickType.SWAP_OFFHAND) {
                moves |= refuses(top, player.getInventory().getItemInOffHand());
            }
        } else if (event.isShiftClick()) {
            moves = refuses(top, event.getCurrentItem()); // 아래 칸에서 Shift+클릭으로 윗 칸에 보냄
        }
        if (moves) {
            event.setCancelled(true);
            deny(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        if (!blockTransfer || !(event.getWhoClicked() instanceof Player player) || player.hasPermission(BYPASS)) {
            return;
        }
        var top = event.getView().getTopInventory();
        if (refuses(top, event.getOldCursor())
                && event.getRawSlots().stream().anyMatch(slot -> slot < top.getSize())) {
            event.setCancelled(true);
            deny(player);
        }
    }

    /** 호퍼·드로퍼·상자 수레 등 자동 이동. 거래 불가 아이템은 허용된 보관 공간 밖으로는 옮겨지지 않는다. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMove(InventoryMoveItemEvent event) {
        if (blockTransfer && refuses(event.getDestination(), event.getItem())) {
            event.setCancelled(true);
        }
    }

    /** 자리가 없어 떨어진 본인 물건({@link #onDrop})은 호퍼와 몹도 가져가지 못한다. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onHopperPickup(InventoryPickupItemEvent event) {
        var item = event.getItem();
        if (item.getOwner() != null || blockTransfer && refuses(event.getInventory(), item.getItemStack())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMobPickup(EntityPickupItemEvent event) {
        if (!(event.getEntity() instanceof Player) && event.getItem().getOwner() != null) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onItemFrame(PlayerInteractEntityEvent event) {
        var player = event.getPlayer();
        if (blockTransfer && event.getRightClicked() instanceof ItemFrame && !player.hasPermission(BYPASS)) {
            ItemStack hand = event.getHand() == org.bukkit.inventory.EquipmentSlot.OFF_HAND
                    ? player.getInventory().getItemInOffHand() : player.getInventory().getItemInMainHand();
            if (Untradable.is(hand)) {
                event.setCancelled(true);
                deny(player);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onArmorStand(PlayerArmorStandManipulateEvent event) {
        if (blockTransfer && !event.getPlayer().hasPermission(BYPASS) && Untradable.is(event.getPlayerItem())) {
            event.setCancelled(true);
            deny(event.getPlayer());
        }
    }
}
