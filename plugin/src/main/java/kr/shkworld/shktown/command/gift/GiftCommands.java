package kr.shkworld.shktown.command.gift;

import kr.shkworld.shktown.core.audit.AdminReason;
import kr.shkworld.shktown.core.gift.GiftMemo;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.gift.GiftStorage;
import kr.shkworld.shktown.persistence.gift.GiftStorage.Gift;
import kr.shkworld.shktown.service.equipment.EquipmentService;
import kr.shkworld.shktown.service.equipment.EquipmentStore.Mail;
import kr.shkworld.shktown.service.gift.GiftBadge;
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
import java.util.function.Predicate;

/**
 * 선물함: 플레이어 {@code /선물함 [받기 <번호>|모두받기]}, 관리자 {@code /shkgift <give|list>}.
 * give의 사유(필수)는 관리 기록에 남고 선물 메모로도 보인다 (POL-101).
 * 수령 순서: 공간 확인(메인) → 수령 기록(비동기, 중복 방지) → 지급(메인). 공간이 부족한 선물은 기록하지 않고 남겨 둔다.
 * 기록 뒤 접속이 끊겼으면 기록을 되돌린다. 기록 뒤 지급 중 예외가 나면 로그에 남기며 (중복 지급보다 유실을 택함) 운영진이 다시 지급한다.
 */
public final class GiftCommands {
    private final JavaPlugin plugin;
    private final GiftStorage storage;
    private final PlayerTasks tasks;
    private final Messages messages;
    private final kr.shkworld.shktown.service.audit.AdminAudit audit;
    /** 소지품이 가득 차 보관한 장비 (EQUIP-REQ-032). 장비 기능이 꺼져 있으면 null. */
    private final EquipmentService equipment;
    private final GiftBadge badge;
    /** 폰 화면이 열려 있는가. 폰의 선물함 쪽은 받을 선물이 없다는 글을 스스로 보인다. */
    private final Predicate<Player> onPhone;

    public GiftCommands(JavaPlugin plugin, GiftStorage storage, PlayerTasks tasks, Messages messages, kr.shkworld.shktown.service.audit.AdminAudit audit,
                        EquipmentService equipment, GiftBadge badge, Predicate<Player> onPhone) {
        this.badge = badge;
        this.onPhone = onPhone;
        this.equipment = equipment;
        this.audit = audit;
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

    /** 한 쪽에 보이는 선물 칸 수 (6줄 중 위 5줄). 더 많으면 맨 아래 줄의 ◀ ▶로 쪽을 넘긴다. */
    static final int GIFT_SLOTS = 45;
    static final int PREV_SLOT = 45;
    static final int PAGE_SLOT = 46;
    static final int NEXT_SLOT = 47;
    static final int CLAIM_ALL_SLOT = 49;
    static final int CLOSE_SLOT = 53;

    private static final class Menu implements org.bukkit.inventory.InventoryHolder {
        /** 보관 중인 장비. 선물보다 앞에 보인다. */
        private final List<Mail> mails;
        private final List<Gift> gifts;
        /** 0부터. 화면을 연 뒤 바뀌는 것은 쪽 번호뿐이고, 선물 목록은 수령 뒤 화면을 다시 열 때 새로 읽는다. */
        private int page;
        private org.bukkit.inventory.Inventory inventory;

        private Menu(List<Mail> mails, List<Gift> gifts, int page) {
            this.mails = mails;
            this.gifts = gifts;
            this.page = page;
        }

        private int pages() {
            return Math.max(1, (mails.size() + gifts.size() + GIFT_SLOTS - 1) / GIFT_SLOTS);
        }

        /** 이 쪽의 화면 칸에 있는 선물, 없으면 null. */
        private Gift at(int slot) {
            int index = page * GIFT_SLOTS + slot - mails.size();
            return slot >= 0 && slot < GIFT_SLOTS && index >= 0 && index < gifts.size() ? gifts.get(index) : null;
        }

        /** 이 쪽의 화면 칸에 있는 보관 장비의 순번, 없으면 -1. */
        private int mailAt(int slot) {
            int index = page * GIFT_SLOTS + slot;
            return slot >= 0 && slot < GIFT_SLOTS && index < mails.size() ? index : -1;
        }

        @Override
        public org.bukkit.inventory.Inventory getInventory() {
            return inventory;
        }
    }

    /**
     * 받을 수 있는 선물을 상자 화면으로 보여 준다. 아이템을 누르면 그 선물, "모두 받기"는 전부를 받는다 (수령은 명령과 같은 경로).
     * @param page 보여 줄 쪽(0부터). 수령 뒤 마지막 쪽이 비면 있는 마지막 쪽으로 당긴다.
     */
    private void open(Player player, boolean refresh, int page) {
        long firstSeen = player.getFirstPlayed();
        tasks.run(player, c -> storage.claimable(c, player.getUniqueId(), System.currentTimeMillis(), firstSeen), gifts -> {
            if (!player.isOnline()) {
                return;
            }
            var mails = mails(player);
            if (gifts.isEmpty() && mails.isEmpty()) {
                if (player.getOpenInventory().getTopInventory().getHolder() instanceof Menu) {
                    player.closeInventory();
                }
                if (!refresh) { // 다 받은 뒤 다시 열 때는 "받았습니다" 안내만 남긴다
                    empty(player);
                }
                return;
            }
            var menu = new Menu(mails, List.copyOf(gifts), 0);
            menu.page = Math.max(0, Math.min(page, menu.pages() - 1));
            menu.inventory = plugin.getServer().createInventory(menu, 54, messages.get("gift.menu-title", "count", mails.size() + gifts.size()));
            render(menu);
            player.openInventory(menu.inventory);
        }, () -> messages.send(player, "gift.unavailable"));
    }

    /** 현재 쪽을 그린다. 맨 아래 줄은 고정 조작 줄(◀ 쪽 ▶ · 모두 받기 · 닫기)이다. */
    private void render(Menu menu) {
        menu.inventory.clear();
        for (int slot = 0; slot < GIFT_SLOTS; slot++) {
            var gift = menu.at(slot);
            int mail = menu.mailAt(slot);
            if (gift != null) {
                menu.inventory.setItem(slot, icon(gift));
            } else if (mail >= 0) {
                menu.inventory.setItem(slot, icon(menu.mails.get(mail)));
            }
        }
        var filler = button(org.bukkit.Material.GRAY_STAINED_GLASS_PANE, null, null);
        for (int slot = GIFT_SLOTS; slot < 54; slot++) {
            menu.inventory.setItem(slot, filler);
        }
        if (menu.page > 0) {
            menu.inventory.setItem(PREV_SLOT, button(org.bukkit.Material.ARROW, "gift.menu-prev", null));
        }
        menu.inventory.setItem(PAGE_SLOT, button(org.bukkit.Material.PAPER, null,
                messages.get("gift.menu-page", "page", menu.page + 1, "pages", menu.pages())));
        if (menu.page < menu.pages() - 1) {
            menu.inventory.setItem(NEXT_SLOT, button(org.bukkit.Material.ARROW, "gift.menu-next", null));
        }
        menu.inventory.setItem(CLAIM_ALL_SLOT, button(org.bukkit.Material.CHEST, "gift.menu-claim-all", null));
        menu.inventory.setItem(CLOSE_SLOT, button(org.bukkit.Material.BARRIER, "gift.menu-close", null));
    }

    /** 받을 것이 없다. */
    private void empty(Player player) {
        badge.recount(player);
        if (!onPhone.test(player)) {
            messages.send(player, "gift.empty");
        }
    }

    private List<Mail> mails(Player player) {
        return equipment == null ? List.of() : equipment.mail(player);
    }

    private ItemStack icon(Mail mail) {
        if (mail.item() == null) {
            return button(org.bukkit.Material.BARRIER, "equipment.menu-unreadable", null);
        }
        var item = mail.item().clone();
        item.editMeta(meta -> {
            var lore = meta.lore() == null ? new ArrayList<net.kyori.adventure.text.Component>() : new ArrayList<>(meta.lore());
            for (var line : List.of(mailHint(mail), messages.get("gift.menu-claim-hint"))) {
                lore.add(line.decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
            }
            meta.lore(lore);
        });
        return item;
    }

    private net.kyori.adventure.text.Component mailHint(Mail mail) {
        if (mail.until() == Mail.FOREVER) {
            return messages.get("equipment.mail-hint");
        }
        long hours = Math.max(1, java.time.Duration.ofMillis(mail.until() - System.currentTimeMillis()).toHours());
        return messages.get("equipment.mail-hint-until", "days", hours / 24, "hours", hours % 24);
    }

    /** 보관 장비 하나를 받는다. 플레이어 데이터 안에서 옮기는 일이라 DB를 거치지 않는다. */
    private EquipmentService.Result claimMail(Player player, int index, Mail mail) {
        var result = equipment.claimMail(player, index, mail.at());
        switch (result) {
            case DONE -> messages.send(player, "gift.claimed", "count", 1);
            case NO_SPACE -> messages.send(player, "gift.no-space");
            case UNREADABLE -> messages.send(player, "equipment.menu-unreadable");
            default -> messages.send(player, "gift.not-found");
        }
        badge.recount(player);
        return result;
    }

    /** 받을 수 있는 보관 장비를 모두 받는다. 앞에서부터 지우므로 뒤에서부터 센다. */
    private int claimMails(Player player) {
        int claimed = 0;
        var mails = mails(player);
        for (int index = mails.size() - 1; index >= 0; index--) {
            if (equipment.claimMail(player, index, mails.get(index).at()) == EquipmentService.Result.DONE) {
                claimed++;
            }
        }
        return claimed;
    }

    /** 화면 표시용 아이콘 (실제 아이템이 아니다: 화면의 모든 클릭을 취소하므로 꺼낼 수 없다). */
    private ItemStack icon(Gift gift) {
        ItemStack item;
        try {
            item = CustomItems.create(gift.itemId(), 1);
        } catch (RuntimeException e) {
            item = new ItemStack(org.bukkit.Material.PAPER);
        }
        item.setAmount(Math.max(1, Math.min(gift.amount(), item.getMaxStackSize())));
        var lore = new ArrayList<net.kyori.adventure.text.Component>();
        // 아이콘 개수는 최대 묶음에서 잘린다 (QA L4-8): 넘으면 첫 줄에서 실제 수량과 잘린 이유를 함께 보인다.
        lore.add(gift.amount() > item.getAmount()
                ? messages.get("gift.menu-amount-over", "amount", gift.amount(), "max", item.getAmount())
                : messages.get("gift.menu-amount", "amount", gift.amount()));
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

    /** @param key 이름 문구 키, null이면 이름을 비운다(쪽 표시·빈 칸) */
    private ItemStack button(org.bukkit.Material material, String key, net.kyori.adventure.text.Component lore) {
        var item = new ItemStack(material);
        item.editMeta(meta -> {
            meta.displayName(key == null
                    ? (lore != null ? lore.decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false)
                            : net.kyori.adventure.text.Component.text(" "))
                    : messages.get(key).decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
            if (key == null) {
                return;
            }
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
            } else if (slot == PREV_SLOT || slot == NEXT_SLOT) {
                int to = menu.page + (slot == NEXT_SLOT ? 1 : -1);
                if (to >= 0 && to < menu.pages()) {
                    // 쪽 넘김은 같은 화면을 다시 그린다 (DB 조회·수령 없음)
                    plugin.getServer().getScheduler().runTask(plugin, () -> {
                        if (player.getOpenInventory().getTopInventory().getHolder() == menu) {
                            menu.page = to;
                            render(menu);
                        }
                    });
                }
                return;
            } else if (slot == CLAIM_ALL_SLOT) {
                target = null;
            } else if (menu.at(slot) != null) {
                // 클릭한 칸은 지금 쪽의 선물 ID로 바꾼다 (쪽을 넘긴 뒤에도 정확히 그 선물)
                target = menu.at(slot).id();
            } else if (menu.mailAt(slot) >= 0) {
                int index = menu.mailAt(slot);
                int mailPage = menu.page;
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    if (player.isOnline() && player.getOpenInventory().getTopInventory().getHolder() == menu
                            && claimMail(player, index, menu.mails.get(index)) == EquipmentService.Result.DONE) {
                        open(player, true, mailPage);
                    }
                });
                return;
            } else {
                return;
            }
            int page = menu.page;
            // 이벤트 안에서는 화면을 바꾸지 않는다. 화면이 그대로일 때만 수령해 연타를 한 번으로 만든다 (처리 중이면 busy 안내).
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (!player.isOnline() || player.getOpenInventory().getTopInventory().getHolder() != menu) {
                    return;
                }
                if (tasks.busy(player.getUniqueId())) {
                    messages.send(player, "common.busy");
                    return;
                }
                player.closeInventory();
                if (target == null) {
                    claimAll(player, true, page);
                } else {
                    claim(player, target, true, page);
                }
            });
        }
    }

    // ---- 플레이어 ----

    private final class PlayerSide implements CommandExecutor {
        @Override
        public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
            if (!(sender instanceof Player player)) {
                messages.send(sender, "common.player-only");
                return true;
            }
            if (tasks.busy(player.getUniqueId())) {
                messages.send(player, "common.busy");
                return true;
            }
            if (args.length == 0) {
                open(player, false, 0);
            } else if (args[0].equals("목록")) {
                list(player);
            } else if (args[0].equals("모두받기")) {
                claimAll(player, false, 0);
            } else if (args[0].equals("받기") && args.length == 2 && args[1].matches("\\d{1,18}")) {
                claim(player, Long.parseLong(args[1]), false, 0);
            } else {
                messages.send(player, "gift.usage");
            }
            return true;
        }
    }

    private void list(Player player) {
        long firstSeen = player.getFirstPlayed();
        tasks.run(player, c -> storage.claimable(c, player.getUniqueId(), System.currentTimeMillis(), firstSeen), gifts -> {
            var mails = mails(player);
            if (gifts.isEmpty() && mails.isEmpty()) {
                empty(player);
                return;
            }
            messages.tell(player, "gift.list-header", "count", mails.size() + gifts.size());
            for (var mail : mails) {
                messages.tell(player, "equipment.mail-entry", "item", mail.item() == null ? messages.get("equipment.menu-unreadable")
                        : mail.item().effectiveName());
            }
            for (var gift : gifts) {
                messages.tell(player, "gift.list-entry", "id", gift.id(), "item", gift.itemId(),
                        "amount", gift.amount(), "memo", gift.memo() == null ? "" : gift.memo());
            }
        }, () -> messages.send(player, "gift.unavailable"));
    }

    /** 보관 장비를 먼저 받고 선물을 받는다. 장비만 받았으면 "선물이 없다"는 안내는 하지 않는다. */
    private void claimAll(Player player, boolean reopen, int page) {
        int claimed = claimMails(player);
        if (claimed > 0) {
            messages.send(player, "gift.claimed", "count", claimed);
        }
        int left = mails(player).size();
        if (left > 0) {
            messages.send(player, "gift.no-space");
            return; // 소지품이 가득 차 선물도 받을 수 없다
        }
        claim(player, null, reopen, page, claimed > 0);
    }

    private void claim(Player player, Long onlyId, boolean reopen, int page) {
        claim(player, onlyId, reopen, page, false);
    }

    /**
     * @param quiet 받을 선물이 없어도 알리지 않는다
     * @param onlyId null이면 받을 수 있는 선물 전부 (공간이 되는 만큼)
     * @param reopen GUI에서 받았으면 처리 뒤 남은 선물로 화면을 다시 연다 (남은 게 없으면 열지 않는다)
     * @param page 다시 열 쪽 (보던 쪽, 비면 앞쪽으로 당김)
     */
    private void claim(Player player, Long onlyId, boolean reopen, int page, boolean quiet) {
        Runnable after = reopen ? () -> {
            if (player.isOnline()) {
                open(player, true, page);
            }
        } : () -> {};
        var uid = player.getUniqueId();
        long firstSeen = player.getFirstPlayed();
        tasks.run(player, c -> storage.claimable(c, uid, System.currentTimeMillis(), firstSeen), gifts -> {
            var candidates = onlyId == null ? gifts : gifts.stream().filter(g -> g.id() == onlyId).toList();
            if (candidates.isEmpty()) {
                if (!quiet) {
                    if (onlyId == null) {
                        empty(player);
                    } else {
                        messages.send(player, "gift.not-found");
                    }
                }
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
                messages.send(player, "gift.no-space");
                return; // 화면은 다시 열지 않는다: 가방을 비울 수 있게 닫힌 채로 둔다
            }
            var skipped = candidates.size() - selected.size();
            var ids = selected.stream().map(Gift::id).toList();
            var now = System.currentTimeMillis();
            tasks.run(uid, c -> {
                // 여러 건의 수령 기록은 한 트랜잭션으로 남긴다 (코드 리뷰 R0-①). 오류면 전부 되돌리고 아무것도 지급하지 않는다.
                var done = new java.util.HashSet<>(storage.claimAll(c, ids, uid, now, firstSeen));
                return selected.stream().filter(gift -> done.contains(gift.id())).toList();
            }, claimed -> {
                deliver(player, claimed, skipped);
                // 공간이 모자라 남긴 선물이 있으면 가방을 비울 수 있게 다시 열지 않는다
                if (skipped == 0) {
                    after.run();
                }
            }, () -> {
                plugin.getLogger().warning("선물 모두 받기 DB 오류로 전부 되돌림(지급 없음): player=" + uid + ", gifts=" + ids);
                messages.send(player, "gift.unavailable");
            });
        }, () -> messages.send(player, "gift.unavailable"));
    }

    private void deliver(Player player, List<Gift> claimed, int skipped) {
        if (claimed.isEmpty()) {
            messages.send(player, "gift.already-claimed");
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
        badge.recount(player);
        messages.send(player, "gift.claimed", "count", given);
        if (skipped > 0) {
            messages.send(player, "gift.left-over", "count", skipped);
        }
    }

    // ---- 관리자 ----

    private final class AdminSide implements CommandExecutor {
        @Override
        public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
            if (!sender.hasPermission("shktown.gift.admin")) {
                messages.send(sender, "common.no-permission");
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
            sender.sendMessage("/shkgift give <all|플레이어> <CraftEngine 아이템ID> <수량 1~64> [만료 일수(예 7일)] <사유...> [-- 받는 사람에게 보일 메모]");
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
        // [만료 일수]는 선택이고 단위를 붙인다(7일): 숫자로 시작하는 사유를 일수로 읽지 않는다
        var daysArgument = args.length >= 5 ? AdminReason.unitCount(args[4], "일", "d") : java.util.OptionalLong.empty();
        boolean hasDays = daysArgument.isPresent();
        long days = daysArgument.orElse(0);
        try {
            amount = Integer.parseInt(args[3]);
        } catch (NumberFormatException e) {
            sender.sendMessage("수량은 숫자여야 합니다.");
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
        // 사유는 관리 기록에만 남는다. 받는 사람에게는 -- 뒤 메모, 없으면 고정 문구를 보인다 (PM 2026-12-19)
        var parsed = GiftMemo.parse(args, hasDays ? 5 : 4);
        if (parsed.memoTooLong()) {
            sender.sendMessage("메모는 " + GiftMemo.MAX_LENGTH + "자 이하여야 합니다.");
            return;
        }
        var request = audit.request(sender, kr.shkworld.shktown.core.audit.AdminAction.COMMAND, "gift.give", parsed.reason());
        if (request == null) {
            return;
        }
        var memo = parsed.shown(net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                .serialize(messages.get("gift.default-memo")));
        var now = System.currentTimeMillis();
        Long expires = days == 0 ? null : now + days * 86_400_000L;
        var finalTarget = target;
        var finalMemo = memo;
        var by = sender.getName();
        var targetName = finalTarget == null ? "전체" : args[1];
        kr.shkworld.shktown.task.PlayerTasks.background(plugin, () -> {
            try (var c = source().getConnection()) {
                long id = kr.shkworld.shktown.persistence.JdbcTransaction.run(c, tx -> {
                    long created = storage.create(tx, finalTarget, itemId, amount, finalMemo, by, now, expires);
                    audit.record(tx, request.done(finalTarget, targetName, "선물 #" + created + " " + itemId + " x" + amount
                            + (expires == null ? "" : " (만료 " + (expires - now) / 86_400_000L + "일)") + " 메모: " + finalMemo, null, null));
                    return created;
                });
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    sender.sendMessage("선물 #" + id + " 등록 완료 (" + (finalTarget == null ? "전체" : args[1]) + ", "
                            + itemId + " x" + amount + ").");
                    var notice = messages.get("gift.arrived");
                    for (var p : plugin.getServer().getOnlinePlayers()) {
                        if (finalTarget == null || p.getUniqueId().equals(finalTarget)) {
                            badge.recount(p);
                            messages.tell(p, notice);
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
        kr.shkworld.shktown.task.PlayerTasks.background(plugin, () -> {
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
