package kr.shkworld.shktown.listener.phone;

import kr.shkworld.shktown.config.reload.LiveConfigs;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.item.Untradable;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * 스마트폰 아이템 (smartphone.md SMARTPHONE-REQ-001~006).
 * <ul>
 *   <li>지급: 접속·리스폰 때 가방(기본 인벤토리·손·장비)에 없으면 1개 준다. 지급 기록은 따로 두지 않는다. 접속 때 2개 이상이면
 *       1개만 남긴다.</li>
 *   <li>보호: 거래 불가 표식, 버리기 금지, 플레이어 인벤토리 밖(상자·창고·본인 전용 보관함 포함)으로 옮기기 금지, 사망 드롭 제외.</li>
 *   <li>열기: 폰을 들고 우클릭, 웅크린 채 손 바꾸기 키(Shift+F, 폰을 들지 않아도 됨), {@code /폰}. 기절 중에는 열 수 없다.</li>
 * </ul>
 * 절도·전당포의 "휴대전화"({@code recycling_phone})와는 다른 아이템이다 (SMARTPHONE-REQ-006).
 */
public final class Smartphone implements Listener, CommandExecutor {
    /** 폰을 둘 수 있는 윗 칸 인벤토리 (자기 인벤토리 화면뿐). */
    private static final Set<InventoryType> OWN = EnumSet.of(InventoryType.CRAFTING, InventoryType.PLAYER,
            InventoryType.CREATIVE);
    private static final long JOIN_DELAY_TICKS = 20L;
    /** 이 틱 안에 이어지는 우클릭은 같은 것으로 본다. */
    private static final int REPEAT_TICKS = 8;

    private final JavaPlugin plugin;
    private final Messages messages;
    private volatile String itemId;
    private volatile String menu;
    private volatile Predicate<UUID> fainted = player -> false;
    private volatile Predicate<Player> aboard = player -> false;
    /** 우클릭으로 마지막에 누른 틱. 한 번 누른 것이 여러 신호로 오거나 누르고 있을 때 다시 열리지 않게 한다. */
    private final Map<UUID, Integer> clicked = new HashMap<>();
    private volatile BiPredicate<Player, Block> fixture = (player, block) -> false;
    private volatile Predicate<Player> yields = player -> false;
    /** 최근 앱 기록 ({@code /폰 최근 <앱>}). 연결 전이면 무시한다. */
    private volatile BiConsumer<Player, String> recent = (player, app) -> { };
    /** 폰에 남은 안내를 지운다. 연결 전이면 무시한다. */
    private volatile Consumer<UUID> clearNotice = player -> { };
    /** CraftEngine 아이템이 준비되기 전에는 지급하지 않는다. */
    private volatile boolean ready;

    /**
     * @param itemId CraftEngine 아이템 ID ({@code phone.item-id})
     * @param menu   폰 메뉴 기본 이름 ({@code ui.phone-menu}). 비우면 안내 문구만
     */
    public Smartphone(JavaPlugin plugin, Messages messages, String itemId, String menu) {
        this.plugin = plugin;
        this.messages = messages;
        this.itemId = Objects.requireNonNull(itemId).trim();
        this.menu = menu == null ? "" : menu.trim();
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        Objects.requireNonNull(plugin.getCommand("폰"), "plugin.yml에 없는 명령: 폰").setExecutor(this);
        CustomItems.afterItemsLoaded(plugin, itemId, () -> {
            try {
                CustomItems.create(itemId, 1);
            } catch (RuntimeException e) {
                plugin.getLogger().severe("스마트폰 아이템을 만들 수 없어 지급하지 않습니다 (phone.item-id 확인): " + itemId + " " + e);
                return;
            }
            ready = true;
            plugin.getServer().getOnlinePlayers().forEach(this::ensure);
        });
    }

    /**
     * 다시 읽기 준비: 새 아이템을 만들 수 있는지 먼저 확인하고, 적용하면 폰이 없는 접속자에게 바로 준다. 이전 ID의 폰은 회수하지 않는다
     * (옮기려면 {@code legacy-items}에 적는다).
     */
    public LiveConfigs.Change prepareReload(ConfigurationSection config) {
        var nextItem = itemId(config);
        var nextMenu = menu(config);
        boolean changed = !nextItem.equals(itemId);
        if (changed) {
            CustomItems.create(nextItem, 1);
        }
        return LiveConfigs.Change.of(() -> {
            menu = nextMenu;
            if (changed) {
                itemId = nextItem;
                ready = true;
                plugin.getServer().getOnlinePlayers().forEach(this::ensure);
            }
        });
    }

    public static String itemId(ConfigurationSection config) {
        return config.getString("phone.item-id", "shktown:service_smartphone").trim();
    }

    public static String menu(ConfigurationSection config) {
        return config.getString("ui.phone-menu", "").trim();
    }

    /** 공통 체력의 기절 판정을 연결한다 (SMARTPHONE-REQ-005, HealthService.isFainted). */
    public void fainted(Predicate<UUID> fainted) {
        this.fainted = Objects.requireNonNull(fainted);
    }

    /** 교통을 타고 있는 동안에는 음식과 회복 아이템만 쓸 수 있다 (TRANSIT-REQ-086, TransitUse.aboard). */
    public void aboard(Predicate<Player> aboard) {
        this.aboard = Objects.requireNonNull(aboard);
    }

    /** 폰을 든 채 우클릭했지만 다른 화면이 열리는 때 (웅크리고 사람을 눌러 여는 프로필, ProfileOpener.claims). */
    public void yields(Predicate<Player> yields) {
        this.yields = Objects.requireNonNull(yields);
    }

    /** 하차벨, 노선도, 개찰구처럼 폰을 든 채 우클릭해도 폰이 열리지 않고 블록이 눌리는 곳 (TransitClicks.fixture). */
    public void fixture(BiPredicate<Player, Block> fixture) {
        this.fixture = Objects.requireNonNull(fixture);
    }

    /** 폰 메뉴가 앱을 열 때 보내는 {@code /폰 최근 <앱 이름>}을 받을 곳 (RecentApps.record). */
    public void recentApps(BiConsumer<Player, String> recent) {
        this.recent = Objects.requireNonNull(recent);
    }

    /** 폰 메뉴가 앱을 열거나({@code /폰 최근 <앱>}) 쪽을 옮길 때({@code /폰 이동}) 앞의 안내를 지울 곳 (PhoneToast.clicked). */
    public void clearNotice(Consumer<UUID> clearNotice) {
        this.clearNotice = Objects.requireNonNull(clearNotice);
    }

    public boolean isPhone(ItemStack item) {
        return item != null && !item.isEmpty() && itemId.equals(CustomItems.id(item));
    }

    /**
     * 어느 손에든 휴대폰을 들고 표지판 같은 엔티티를 우클릭했으면 연다. 클라이언트가 이어서 물건을 쓴 신호까지 보내도 한 번만 열린다.
     *
     * @return 휴대폰을 들고 있었으면 true
     */
    public boolean openHeld(Player player) {
        if (!isPhone(player.getInventory().getItemInMainHand()) && !isPhone(player.getInventory().getItemInOffHand())) {
            return false;
        }
        openOnce(player);
        return true;
    }

    private void openOnce(Player player) {
        int now = plugin.getServer().getCurrentTick();
        var last = clicked.put(player.getUniqueId(), now);
        if (last == null || now - last > REPEAT_TICKS) {
            open(player);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        clicked.remove(event.getPlayer().getUniqueId());
    }

    // ---------------------------------------------------------------- 지급

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        var id = event.getPlayer().getUniqueId();
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            var player = plugin.getServer().getPlayer(id);
            if (player != null) {
                removeExtras(player);
                ensure(player);
            }
        }, JOIN_DELAY_TICKS);
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        var id = event.getPlayer().getUniqueId();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            var player = plugin.getServer().getPlayer(id);
            if (player != null) {
                ensure(player);
            }
        });
    }

    /** 가방에 없으면 1개 준다. 기본 인벤토리에 자리가 없으면 다음 접속·리스폰 때 다시 시도한다 (바닥에 떨어뜨리지 않음). */
    void ensure(Player player) {
        if (!ready || player.isDead() || count(player) > 0) {
            return;
        }
        ItemStack phone;
        try {
            phone = Untradable.mark(CustomItems.create(itemId, 1));
        } catch (RuntimeException e) {
            plugin.getLogger().warning("스마트폰을 만들지 못했습니다: " + e);
            return;
        }
        if (!CustomItems.canReceive(player, phone)) {
            messages.send(player, "phone.no-space");
            return;
        }
        CustomItems.give(player, phone);
        messages.send(player, "phone.given");
    }

    private int count(Player player) {
        int count = 0;
        for (var item : player.getInventory().getContents()) {
            if (isPhone(item)) {
                count += item.getAmount();
            }
        }
        return count + (isPhone(player.getItemOnCursor()) ? player.getItemOnCursor().getAmount() : 0);
    }

    /** 복사·버그로 2개 이상이면 첫 1개만 남긴다 (SMARTPHONE-REQ-002). */
    private void removeExtras(Player player) {
        var inventory = player.getInventory();
        boolean kept = false;
        int removed = 0;
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            var item = inventory.getItem(slot);
            if (!isPhone(item)) {
                continue;
            }
            if (!kept) {
                kept = true;
                if (item.getAmount() > 1) {
                    removed += item.getAmount() - 1;
                    item.setAmount(1);
                }
                continue;
            }
            removed += item.getAmount();
            inventory.setItem(slot, null);
        }
        if (removed > 0) {
            plugin.getLogger().warning("스마트폰 중복 " + removed + "개를 회수했습니다: " + player.getUniqueId());
        }
    }

    // ---------------------------------------------------------------- 보호

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDeath(PlayerDeathEvent event) {
        // 다시 받으므로 떨어뜨리지 않는다 (다른 사람이 줍지 못하게).
        event.getDrops().removeIf(this::isPhone);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        if (isPhone(event.getItemDrop().getItemStack())) {
            event.setCancelled(true);
            event.getPlayer().sendActionBar(messages.get("phone.blocked"));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        // 화면 밖으로 버리기 (커서·Q 키)
        if ((event.getClick() == ClickType.DROP || event.getClick() == ClickType.CONTROL_DROP)
                && isPhone(event.getCurrentItem())
                || event.getSlotType() == InventoryType.SlotType.OUTSIDE && isPhone(event.getCursor())) {
            event.setCancelled(true);
            messages.refused(player, "phone.blocked");
            return;
        }
        var top = event.getView().getTopInventory();
        if (own(top)) {
            return;
        }
        boolean clickedTop = event.getRawSlot() >= 0 && event.getRawSlot() < top.getSize();
        boolean moves;
        if (clickedTop) {
            moves = isPhone(event.getCursor())
                    || event.getClick() == ClickType.NUMBER_KEY && event.getHotbarButton() >= 0
                    && isPhone(player.getInventory().getItem(event.getHotbarButton()))
                    || event.getClick() == ClickType.SWAP_OFFHAND && isPhone(player.getInventory().getItemInOffHand());
        } else {
            moves = event.isShiftClick() && isPhone(event.getCurrentItem());
        }
        if (moves) {
            event.setCancelled(true);
            messages.refused(player, "phone.blocked");
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        var top = event.getView().getTopInventory();
        if (!own(top) && isPhone(event.getOldCursor())
                && event.getRawSlots().stream().anyMatch(slot -> slot < top.getSize())) {
            event.setCancelled(true);
        }
    }

    private static boolean own(Inventory inventory) {
        return inventory == null || OWN.contains(inventory.getType());
    }

    // ---------------------------------------------------------------- 열기

    /** CraftEngine 아이템 상호작용보다 먼저 받아 취소한다. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onUse(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        if (!isPhone(event.getItem())) {
            return;
        }
        if (yields.test(event.getPlayer())) {
            return;
        }
        if (event.getAction() == Action.RIGHT_CLICK_BLOCK && fixture.test(event.getPlayer(), event.getClickedBlock())) {
            event.setUseItemInHand(Event.Result.DENY);
            return;
        }
        event.setCancelled(true);
        // 양손 이벤트가 두 번 오므로 주 손 쪽에서만 연다 (보조 손에 든 경우는 보조 손 이벤트에서).
        var hand = event.getHand();
        var player = event.getPlayer();
        if (hand == org.bukkit.inventory.EquipmentSlot.OFF_HAND && isPhone(player.getInventory().getItemInMainHand())) {
            return;
        }
        openOnce(player);
    }

    /** Shift+F: 웅크린 채 손 바꾸기 키. 폰을 들지 않아도 열고, 손 바꾸기는 취소한다. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        if (!event.getPlayer().isSneaking()) {
            return;
        }
        event.setCancelled(true);
        open(event.getPlayer());
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "common.player-only");
            return true;
        }
        if (args.length == 2 && args[0].equals("최근")) {
            clearNotice.accept(player.getUniqueId());
            recent.accept(player, args[1]);   // 조용히 기록만 한다(폰 메뉴의 클릭 동작)
            return true;
        }
        if (args.length == 1 && args[0].equals("이동")) {
            clearNotice.accept(player.getUniqueId());
            return true;
        }
        open(player);
        return true;
    }

    void open(Player player) {
        if (fainted.test(player.getUniqueId())) {
            messages.send(player, "phone.fainted");
            return;
        }
        if (aboard.test(player)) {
            messages.send(player, "phone.aboard");
            return;
        }
        var shkui = plugin.getServer().getPluginCommand("shkui");
        if (menu.isEmpty() || shkui == null || shkui.getExecutor() == plugin) {
            messages.send(player, "phone.menu-not-ready");
            return;
        }
        plugin.getServer().dispatchCommand(plugin.getServer().getConsoleSender(),
                "shkui open " + menu + " " + player.getName());
    }
}
