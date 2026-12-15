package kr.shkworld.shktown.command.gift;

import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.gift.GiftStorage;
import kr.shkworld.shktown.persistence.gift.GiftStorage.Gift;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 선물함: 플레이어 {@code /선물함 [받기 <번호>|모두받기]}, 관리자 {@code /shkgift <give|list>}.
 * 수령 순서: 공간 확인(메인) → 수령 기록(비동기, 중복 방지) → 지급(메인). 공간이 부족한 선물은 기록하지 않고 남겨 둔다.
 * 기록 뒤 접속이 끊겼으면 기록을 되돌린다. 기록 뒤 지급 중 예외가 나면 로그에 남기며 (중복 지급보다 유실을 택함) 운영진이 다시 지급한다.
 */
public final class GiftCommands {
    private final JavaPlugin plugin;
    private final GiftStorage storage;
    private final PlayerTasks tasks;
    private final Messages messages;

    public GiftCommands(JavaPlugin plugin, GiftStorage storage, PlayerTasks tasks, Messages messages) {
        this.plugin = plugin;
        this.storage = storage;
        this.tasks = tasks;
        this.messages = messages;
    }

    public void enable() {
        Objects.requireNonNull(plugin.getCommand("선물함"), "plugin.yml에 없는 명령: 선물함").setExecutor(new PlayerSide());
        Objects.requireNonNull(plugin.getCommand("shkgift"), "plugin.yml에 없는 명령: shkgift").setExecutor(new AdminSide());
        plugin.getServer().getPluginManager().registerEvents(new MenuListener(), plugin);
    }

    // ---- 플레이어 GUI (POLICIES-POL-060: 실제 플레이어용 선물함은 GUI) ----

    /** 한 화면에 보이는 선물 칸 수 (6줄 중 위 5줄). 더 많으면 "모두 받기"로 받는다. */
    static final int GIFT_SLOTS = 45;
    static final int CLAIM_ALL_SLOT = 49;
    static final int CLOSE_SLOT = 53;

    private static final class Menu implements org.bukkit.inventory.InventoryHolder {
        private final List<Gift> gifts;
        private org.bukkit.inventory.Inventory inventory;

        private Menu(List<Gift> gifts) {
            this.gifts = gifts;
        }

        @Override
        public org.bukkit.inventory.Inventory getInventory() {
            return inventory;
        }
    }

    /** 받을 수 있는 선물을 상자 화면으로 보여 준다. 아이템을 누르면 그 선물, "모두 받기"는 전부를 받는다 (수령은 명령과 같은 경로). */
    private void open(Player player, boolean refresh) {
        long firstSeen = player.getFirstPlayed();
        tasks.run(player, c -> storage.claimable(c, player.getUniqueId(), System.currentTimeMillis(), firstSeen), gifts -> {
            if (!player.isOnline()) {
                return;
            }
            if (gifts.isEmpty()) {
                if (player.getOpenInventory().getTopInventory().getHolder() instanceof Menu) {
                    player.closeInventory();
                }
                if (!refresh) { // 다 받은 뒤 다시 열 때는 "받았습니다" 안내만 남긴다
                    player.sendMessage(messages.get("gift.empty"));
                }
                return;
            }
            var menu = new Menu(List.copyOf(gifts));
            menu.inventory = plugin.getServer().createInventory(menu, 54, messages.get("gift.menu-title", "count", gifts.size()));
            for (int slot = 0; slot < Math.min(GIFT_SLOTS, gifts.size()); slot++) {
                menu.inventory.setItem(slot, icon(gifts.get(slot)));
            }
            menu.inventory.setItem(CLAIM_ALL_SLOT, button(org.bukkit.Material.CHEST, "gift.menu-claim-all",
                    gifts.size() > GIFT_SLOTS ? messages.get("gift.menu-more", "count", gifts.size() - GIFT_SLOTS) : null));
            menu.inventory.setItem(CLOSE_SLOT, button(org.bukkit.Material.BARRIER, "gift.menu-close", null));
            player.openInventory(menu.inventory);
        }, () -> player.sendMessage(messages.get("gift.unavailable")));
    }

    /** 화면 표시용 아이콘 (실제 아이템이 아니다: 화면의 모든 클릭을 취소하므로 꺼낼 수 없다). */
    private ItemStack icon(Gift gift) {
        ItemStack item;
        try {
            item = CustomItems.create(gift.itemId(), 1);
            item.setAmount(Math.max(1, Math.min(gift.amount(), item.getMaxStackSize())));
        } catch (RuntimeException e) {
            item = new ItemStack(org.bukkit.Material.PAPER);
        }
        var lore = new ArrayList<net.kyori.adventure.text.Component>();
        lore.add(messages.get("gift.menu-amount", "amount", gift.amount()));
        if (gift.memo() != null && !gift.memo().isBlank()) {
            lore.add(messages.get("gift.menu-memo", "memo", gift.memo()));
        }
        if (gift.expiresAt() != null) {
            lore.add(messages.get("gift.menu-expires", "date",
                    java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(java.time.ZoneId.systemDefault())
                            .format(java.time.Instant.ofEpochMilli(gift.expiresAt()))));
        }
        lore.add(messages.get("gift.menu-claim-hint"));
        item.editMeta(meta -> meta.lore(lore.stream()
                .map(line -> line.decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false)).toList()));
        return item;
    }

    private ItemStack button(org.bukkit.Material material, String key, net.kyori.adventure.text.Component lore) {
        var item = new ItemStack(material);
        item.editMeta(meta -> {
            meta.displayName(messages.get(key).decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
            if (lore != null) {
                meta.lore(List.of(lore.decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false)));
            }
        });
        return item;
    }

    private final class MenuListener implements org.bukkit.event.Listener {
        @org.bukkit.event.EventHandler
        public void onDrag(org.bukkit.event.inventory.InventoryDragEvent event) {
            if (event.getView().getTopInventory().getHolder() instanceof Menu) {
                event.setCancelled(true);
            }
        }

        @org.bukkit.event.EventHandler
        public void onClick(org.bukkit.event.inventory.InventoryClickEvent event) {
            if (!(event.getView().getTopInventory().getHolder() instanceof Menu menu)) {
                return;
            }
            // 화면의 아이콘은 꺼낼 수 없고, 아래 가방에서 위로 옮기는 조작(Shift·숫자키·모으기)도 모두 막는다.
            event.setCancelled(true);
            int slot = event.getRawSlot();
            // 수령은 일반 왼쪽·오른쪽 클릭만 (POL-066). Shift·숫자키·더블클릭 같은 조작은 아무 일도 하지 않는다.
            var click = event.getClick();
            if (!(event.getWhoClicked() instanceof Player player) || slot < 0 || slot >= menu.inventory.getSize()
                    || (click != org.bukkit.event.inventory.ClickType.LEFT && click != org.bukkit.event.inventory.ClickType.RIGHT)) {
                return;
            }
            Long target;
            if (slot == CLOSE_SLOT) {
                plugin.getServer().getScheduler().runTask(plugin, () -> player.closeInventory());
                return;
            } else if (slot == CLAIM_ALL_SLOT) {
                target = null;
            } else if (slot < Math.min(GIFT_SLOTS, menu.gifts.size())) {
                target = menu.gifts.get(slot).id();
            } else {
                return;
            }
            // 이벤트 안에서는 화면을 바꾸지 않는다. 화면이 그대로일 때만 수령해 연타를 한 번으로 만든다 (처리 중이면 busy 안내).
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (!player.isOnline() || player.getOpenInventory().getTopInventory().getHolder() != menu) {
                    return;
                }
                if (tasks.busy(player.getUniqueId())) {
                    player.sendMessage(messages.get("common.busy"));
                    return;
                }
                player.closeInventory();
                claim(player, target, true);
            });
        }
    }

    // ---- 플레이어 ----

    private final class PlayerSide implements CommandExecutor {
        @Override
        public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(messages.get("common.player-only"));
                return true;
            }
            if (tasks.busy(player.getUniqueId())) {
                player.sendMessage(messages.get("common.busy"));
                return true;
            }
            if (args.length == 0) {
                open(player, false);
            } else if (args[0].equals("목록")) {
                list(player);
            } else if (args[0].equals("모두받기")) {
                claim(player, null, false);
            } else if (args[0].equals("받기") && args.length == 2 && args[1].matches("\\d{1,18}")) {
                claim(player, Long.parseLong(args[1]), false);
            } else {
                player.sendMessage(messages.get("gift.usage"));
            }
            return true;
        }
    }

    private void list(Player player) {
        long firstSeen = player.getFirstPlayed();
        tasks.run(player, c -> storage.claimable(c, player.getUniqueId(), System.currentTimeMillis(), firstSeen), gifts -> {
            if (gifts.isEmpty()) {
                player.sendMessage(messages.get("gift.empty"));
                return;
            }
            player.sendMessage(messages.get("gift.list-header", "count", gifts.size()));
            for (var gift : gifts) {
                player.sendMessage(messages.get("gift.list-entry", "id", gift.id(), "item", gift.itemId(),
                        "amount", gift.amount(), "memo", gift.memo() == null ? "" : gift.memo()));
            }
        }, () -> player.sendMessage(messages.get("gift.unavailable")));
    }

    /**
     * @param onlyId null이면 받을 수 있는 선물 전부 (공간이 되는 만큼)
     * @param reopen GUI에서 받았으면 처리 뒤 남은 선물로 화면을 다시 연다 (남은 게 없으면 열지 않는다)
     */
    private void claim(Player player, Long onlyId, boolean reopen) {
        Runnable after = reopen ? () -> {
            if (player.isOnline()) {
                open(player, true);
            }
        } : () -> {};
        var uid = player.getUniqueId();
        long firstSeen = player.getFirstPlayed();
        tasks.run(player, c -> storage.claimable(c, uid, System.currentTimeMillis(), firstSeen), gifts -> {
            var candidates = onlyId == null ? gifts : gifts.stream().filter(g -> g.id() == onlyId).toList();
            if (candidates.isEmpty()) {
                player.sendMessage(messages.get(onlyId == null ? "gift.empty" : "gift.not-found"));
                after.run();
                return;
            }
            // 공간 확인: 누적해서 들어가는 선물만 고른다. 못 고른 선물은 기록하지 않고 남긴다.
            var selected = new ArrayList<Gift>();
            var stacks = new ArrayList<ItemStack>();
            for (var gift : candidates) {
                ItemStack item;
                try {
                    item = CustomItems.create(gift.itemId(), gift.amount());
                } catch (RuntimeException e) {
                    plugin.getLogger().warning("선물 아이템을 만들 수 없어 건너뜀: gift=" + gift.id() + ", item=" + gift.itemId());
                    continue;
                }
                stacks.add(item);
                if (CustomItems.canReceive(player, stacks.toArray(ItemStack[]::new))) {
                    selected.add(gift);
                } else {
                    stacks.removeLast();
                }
            }
            if (selected.isEmpty()) {
                player.sendMessage(messages.get("gift.no-space"));
                return; // 화면은 다시 열지 않는다: 가방을 비울 수 있게 닫힌 채로 둔다
            }
            var skipped = candidates.size() - selected.size();
            tasks.run(uid, c -> {
                var claimed = new ArrayList<Gift>();
                var now = System.currentTimeMillis();
                for (var gift : selected) {
                    if (storage.claim(c, gift.id(), uid, now, firstSeen)) {
                        claimed.add(gift);
                    }
                }
                return claimed;
            }, claimed -> {
                deliver(player, claimed, skipped);
                // 공간이 모자라 남긴 선물이 있으면 가방을 비울 수 있게 다시 열지 않는다
                if (skipped == 0) {
                    after.run();
                }
            }, () -> player.sendMessage(messages.get("gift.unavailable")));
        }, () -> player.sendMessage(messages.get("gift.unavailable")));
    }

    private void deliver(Player player, List<Gift> claimed, int skipped) {
        if (claimed.isEmpty()) {
            player.sendMessage(messages.get("gift.already-claimed"));
            return;
        }
        var uid = player.getUniqueId();
        if (!player.isOnline()) {
            // 접속이 끊겨 줄 수 없다: 기록을 되돌려 다음 접속에 받을 수 있게 한다.
            tasks.run(uid, c -> {
                for (var gift : claimed) {
                    storage.unclaim(c, gift.id(), uid);
                }
                return null;
            }, ignored -> {
            }, () -> plugin.getLogger().severe("선물 수령 기록 되돌리기 실패(받은 것으로 남음): player=" + uid
                    + ", gifts=" + claimed.stream().map(Gift::id).toList()));
            return;
        }
        int given = 0;
        for (var gift : claimed) {
            try {
                int overflow = CustomItems.give(player, CustomItems.create(gift.itemId(), gift.amount()));
                if (overflow > 0) {
                    plugin.getLogger().warning("선물 지급 중 공간 부족 (초과분 드롭): player=" + uid + ", gift=" + gift.id());
                }
                given++;
            } catch (RuntimeException e) {
                plugin.getLogger().log(java.util.logging.Level.SEVERE,
                        "선물 지급 실패 (수령 기록은 남음, 운영진 재지급 필요): player=" + uid + ", gift=" + gift.id(), e);
            }
        }
        player.saveData();
        player.sendMessage(messages.get("gift.claimed", "count", given));
        if (skipped > 0) {
            player.sendMessage(messages.get("gift.left-over", "count", skipped));
        }
    }

    // ---- 관리자 ----

    private final class AdminSide implements CommandExecutor {
        @Override
        public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
            if (!sender.hasPermission("shktown.gift.admin")) {
                sender.sendMessage(messages.get("common.no-permission"));
                return true;
            }
            if (args.length >= 1 && args[0].equalsIgnoreCase("list")) {
                adminList(sender);
                return true;
            }
            if (args.length >= 4 && args[0].equalsIgnoreCase("give")) {
                adminGive(sender, args);
                return true;
            }
            sender.sendMessage("/shkgift give <all|플레이어> <CraftEngine 아이템ID> <수량 1~64> [만료 일수, 0=없음] [메모]");
            sender.sendMessage("/shkgift list");
            return true;
        }
    }

    private void adminGive(CommandSender sender, String[] args) {
        UUID target = null;
        if (!args[1].equalsIgnoreCase("all")) {
            var online = plugin.getServer().getPlayerExact(args[1]);
            var offline = online != null ? online : plugin.getServer().getOfflinePlayerIfCached(args[1]);
            if (offline == null) {
                sender.sendMessage("서버에 접속한 적이 없는 플레이어입니다: " + args[1]);
                return;
            }
            target = offline.getUniqueId();
        }
        var itemId = args[2];
        int amount;
        long days = 0;
        try {
            amount = Integer.parseInt(args[3]);
            if (args.length >= 5) {
                days = Long.parseLong(args[4]);
            }
        } catch (NumberFormatException e) {
            sender.sendMessage("수량과 일수는 숫자여야 합니다.");
            return;
        }
        if (amount < 1 || amount > 64 || days < 0 || days > 3650) {
            sender.sendMessage("수량은 1~64, 만료 일수는 0~3650이어야 합니다.");
            return;
        }
        try {
            CustomItems.create(itemId, amount);
        } catch (RuntimeException e) {
            sender.sendMessage("등록되지 않은 아이템입니다: " + itemId);
            return;
        }
        var memo = args.length >= 6 ? String.join(" ", java.util.Arrays.copyOfRange(args, 5, args.length)) : null;
        if (memo != null && memo.length() > 100) {
            memo = memo.substring(0, 100);
        }
        var now = System.currentTimeMillis();
        Long expires = days == 0 ? null : now + days * 86_400_000L;
        var finalTarget = target;
        var finalMemo = memo;
        var by = sender.getName();
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            try (var c = source().getConnection()) {
                long id = storage.create(c, finalTarget, itemId, amount, finalMemo, by, now, expires);
                plugin.getLogger().info("선물 등록: id=" + id + ", target=" + (finalTarget == null ? "ALL" : finalTarget)
                        + ", item=" + itemId + " x" + amount + ", by=" + by);
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    sender.sendMessage("선물 #" + id + " 등록 완료 (" + (finalTarget == null ? "전체" : args[1]) + ", "
                            + itemId + " x" + amount + ").");
                    var notice = messages.get("gift.arrived");
                    for (var p : plugin.getServer().getOnlinePlayers()) {
                        if (finalTarget == null || p.getUniqueId().equals(finalTarget)) {
                            p.sendMessage(notice);
                        }
                    }
                });
            } catch (Exception e) {
                plugin.getLogger().log(java.util.logging.Level.WARNING, "선물 등록 실패", e);
                plugin.getServer().getScheduler().runTask(plugin, () -> sender.sendMessage("선물을 등록하지 못했습니다."));
            }
        });
    }

    private void adminList(CommandSender sender) {
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            var lines = new ArrayList<String>();
            try (var c = source().getConnection()) {
                for (var gift : storage.recent(c, 10)) {
                    lines.add("#" + gift.id() + " " + gift.kind() + (gift.targetUuid() == null ? "" : " " + gift.targetUuid())
                            + " " + gift.itemId() + " x" + gift.amount() + " 수령 " + storage.claimCount(c, gift.id())
                            + "명, 만료 " + (gift.expiresAt() == null ? "없음" : new java.util.Date(gift.expiresAt()))
                            + ", by " + gift.createdBy());
                }
            } catch (Exception e) {
                plugin.getLogger().log(java.util.logging.Level.WARNING, "선물 조회 실패", e);
                lines.add("조회하지 못했습니다.");
            }
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                sender.sendMessage(lines.isEmpty() ? "등록된 선물이 없습니다." : "최근 선물:");
                lines.forEach(sender::sendMessage);
            });
        });
    }

    private javax.sql.DataSource source;

    public GiftCommands source(javax.sql.DataSource source) {
        this.source = source;
        return this;
    }

    private javax.sql.DataSource source() {
        return source;
    }
}
