package kr.shkworld.shktown.listener.pawn;

import kr.shkworld.shktown.core.common.Won;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.pawn.PawnDesk;
import kr.shkworld.shktown.core.pawn.PawnDesk.Result;
import kr.shkworld.shktown.config.profession.ProfessionConfig;
import kr.shkworld.shktown.core.pawn.AppraisalRules;
import kr.shkworld.shktown.core.pawn.PawnRules;
import kr.shkworld.shktown.service.economy.ItemPurchaseService;
import kr.shkworld.shktown.service.economy.ItemPurchases;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 전당포 NPC 화면 (전당포 시스템 기획서 12-18 개정, 확정): 판매(정상 도난품 고정가)·뒷거래(현금다발 80%)·대리 감정
 * ({@link AppraisalSessions})·구매(감정용 돋보기 묶음, 감정 라이센스 [임시]). 12-18 개정 전의 무료 개봉은 대리 감정으로 대체됐다.
 * {@code /shkpawn open <플레이어>}는 콘솔·운영진 전용이다 (전당포 NPC가 실행). {@code pawnshop.enabled}가 false면 열지 않는다.
 *
 * <p>모든 거래는 메인 스레드에서 클릭 한 번에 끝난다: 회수 → 지급, 지급 실패 시 복원 ({@link PawnDesk}). 지급 재원(발행/국고)이
 * 미정이라 지급은 {@link #pay} 한 곳에서 Vault 입금으로 한다.
 */
public final class Pawnshop implements Listener, CommandExecutor {
    public static final String ADMIN = "shktown.pawnshop.admin";
    /** 돋보기 묶음 구매의 거래 유형 = 국고 수입원 이름 (장부 종류는 PAWN_BUY). */
    public static final String MAGNIFIER_TX_TYPE = "PAWN_MAGNIFIER";
    /** 감정 라이센스 구매 명령 (전문 라이센스 공통 절차). */
    private static final String LICENSE_COMMAND = "감정 라이센스구매";

    private enum Page { MAIN, SELL, CASH, BUY }

    /**
     * 감정·구매에 필요한 것. {@code appraisal}이 null이면(설정 오류) 대리 감정·구매를 끈다.
     *
     * @param purchases 돋보기 구매 (없으면 구매 불가). 감정 라이센스·자격증 아이템은 {@code sessions.license()}(appraisal.yml)
     */
    public record Appraising(AppraisalRules appraisal, AppraisalSessions.Services sessions, ItemPurchaseService purchases) {
        public static final Appraising NONE = new Appraising(null, AppraisalSessions.Services.NONE, null);
    }

    private static final int SLOT_SELL = 10;
    private static final int SLOT_CASH = 12;
    private static final int SLOT_APPRAISE = 14;
    private static final int SLOT_BUY = 16;
    private static final int SLOT_MAGNIFIER = 11;
    private static final int SLOT_LICENSE = 15;

    private record Action(String item, int slot, String bundleId) {}

    private static final class Menu implements InventoryHolder {
        private final Page page;
        private final Map<Integer, Action> actions = new HashMap<>();
        private Inventory inventory;

        Menu(Page page) {
            this.page = page;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final JavaPlugin plugin;
    private final Messages messages;
    private final ServiceGate gate;
    private final boolean enabled;
    private final PawnDesk desk;
    private final NamespacedKey principalKey;
    private final NamespacedKey bundleKey;
    /** CraftEngine에 없는 아이템 (아이템 로드 뒤 채운다). */
    private final Set<String> missing = new HashSet<>();
    /** 교환 기록 (QA P-1). 없거나 아직 못 읽었으면 뒷거래를 막는다. */
    private final javax.sql.DataSource database;
    private final kr.shkworld.shktown.persistence.pawn.PawnExchangeStorage exchanges =
            new kr.shkworld.shktown.persistence.pawn.PawnExchangeStorage();
    private kr.shkworld.shktown.task.PlayerTasks tasks;
    private volatile boolean exchangesLoaded;
    private final Appraising appraising;
    private AppraisalSessions sessions;
    private ItemPurchases purchases;
    private kr.shkworld.shktown.service.alpha.PlayEvents events = kr.shkworld.shktown.service.alpha.PlayEvents.NONE;

    /** 알파 플레이 이벤트 (감정 결과·취소). {@link #enable()} 전에 지정한다. */
    public void playEvents(kr.shkworld.shktown.service.alpha.PlayEvents events) {
        this.events = events == null ? kr.shkworld.shktown.service.alpha.PlayEvents.NONE : events;
    }

    public Pawnshop(JavaPlugin plugin, Messages messages, ServiceGate gate, boolean enabled, PawnRules rules,
                    javax.sql.DataSource database, Appraising appraising) {
        this.appraising = appraising;
        this.database = database;
        this.plugin = plugin;
        this.messages = messages;
        this.gate = gate;
        this.enabled = enabled;
        this.desk = new PawnDesk(rules);
        this.principalKey = new NamespacedKey(plugin, "pawn_principal");
        this.bundleKey = new NamespacedKey(plugin, "pawn_bundle_id");
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        Objects.requireNonNull(plugin.getCommand("shkpawn"), "plugin.yml에 없는 명령: shkpawn").setExecutor(this);
        var rules = desk.rules();
        var ids = new java.util.LinkedHashSet<String>();
        ids.addAll(rules.prices().keySet());
        ids.addAll(rules.cash().keySet());
        rules.appraisals().forEach((item, appraisal) -> {
            ids.add(item);
            ids.addAll(appraisal.items());
        });
        if (appraising.appraisal() != null) {
            ids.add(appraising.appraisal().magnifierItem());
        }
        if (database != null) {
            try {
                exchanges.initialize(database);
                tasks = new kr.shkworld.shktown.task.PlayerTasks(plugin, database);
                tasks.run(new UUID(0, 0), exchanges::all, loaded -> {
                    desk.markExchanged(loaded);
                    exchangesLoaded = true;
                    plugin.getLogger().info("[전당포] 교환 기록 " + loaded.size() + "건을 읽었습니다.");
                }, () -> plugin.getLogger().severe("[전당포] 교환 기록을 읽지 못해 뒷거래를 막습니다."));
            } catch (java.io.IOException | java.sql.SQLException | RuntimeException e) {
                plugin.getLogger().log(java.util.logging.Level.SEVERE, "[전당포] 교환 기록 테이블을 준비하지 못해 뒷거래를 막습니다.", e);
            }
        } else {
            plugin.getLogger().warning("[전당포] database 설정이 없어 뒷거래(현금다발 교환)·대리 감정·구매를 막습니다.");
        }
        if (appraising.appraisal() != null) {
            sessions = new AppraisalSessions(plugin, messages, gate, enabled, rules, appraising.appraisal(),
                    id -> !missing.contains(id), this::give, tasks, appraising.sessions(), player -> open(player, Page.MAIN));
            sessions.playEvents(events);
            sessions.enable();
            if (tasks != null && appraising.purchases() != null) {
                purchases = new ItemPurchases(plugin, tasks, appraising.purchases());
            }
        } else {
            plugin.getLogger().warning("[전당포] 감정 설정(pawnshop.yml appraisal)이 없어 대리 감정·구매를 막습니다.");
        }
        CustomItems.afterItemsLoaded(plugin, ids.iterator().next(), () -> {
            // 감정 라이센스 설정은 직업 초기화 뒤에 생기므로 아이템 로드 시점에 더한다
            appraising.sessions().license().get().ifPresent(config -> ids.add(config.certificateItem()));
            for (var id : ids) {
                try {
                    CustomItems.create(id, 1);
                } catch (RuntimeException e) {
                    missing.add(id);
                }
            }
            if (!missing.isEmpty()) {
                plugin.getLogger().warning("[전당포] CraftEngine에 없는 아이템: " + missing
                        + " (판매 품목은 빠지고, 이 아이템이 나오는 감정은 꺼집니다)");
            }
        });
        plugin.getLogger().info("[전당포] " + (enabled ? "켜짐" : "꺼짐(pawnshop.enabled: false)") + ", 판매 "
                + rules.prices().size() + "종, 현금다발 " + rules.cash().size() + "종, 감정 " + rules.appraisals().size() + "종");
    }

    /** 서버 종료: 진행 중 감정을 취소한다. */
    public void close() {
        if (sessions != null) {
            sessions.close();
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission(ADMIN)) {
            sender.sendMessage("권한이 없습니다.");
            return true;
        }
        if (args.length != 2 || !args[0].equalsIgnoreCase("open")) {
            return false;
        }
        var player = plugin.getServer().getPlayerExact(args[1]);
        if (player == null) {
            sender.sendMessage("접속 중인 플레이어가 아닙니다: " + args[1]);
        } else if (!enabled) {
            player.sendMessage(messages.get("pawnshop.disabled"));
        } else {
            open(player, Page.MAIN);
        }
        return true;
    }

    // ---------------------------------------------------------------- 화면

    private void open(Player player, Page page) {
        var menu = new Menu(page);
        var title = messages.get("pawnshop.title-" + page.name().toLowerCase(java.util.Locale.ROOT));
        menu.inventory = plugin.getServer().createInventory(menu, page == Page.CASH ? 54 : 27, title);
        switch (page) {
            case MAIN -> {
                menu.inventory.setItem(SLOT_SELL, button(Material.EMERALD, "pawnshop.button-sell"));
                menu.inventory.setItem(SLOT_CASH, button(Material.GOLD_INGOT, "pawnshop.button-cash"));
                menu.inventory.setItem(SLOT_APPRAISE, lored(button(Material.SPYGLASS, "pawnshop.button-appraise"),
                        appraising.appraisal() == null ? List.of() : List.of(messages.get("pawnshop.appraise-lore",
                                "fee", Won.format(appraising.appraisal().proxyFee())))));
                menu.inventory.setItem(SLOT_BUY, button(Material.CHEST, "pawnshop.button-buy"));
            }
            case SELL -> fillSell(player, menu);
            case CASH -> fillCash(player, menu);
            case BUY -> fillBuy(menu);
        }
        if (page != Page.MAIN) {
            menu.inventory.setItem(menu.inventory.getSize() - 1, button(Material.ARROW, "pawnshop.button-back"));
        }
        player.openInventory(menu.inventory);
    }

    private void fillSell(Player player, Menu menu) {
        int slot = 0;
        for (var entry : desk.rules().prices().entrySet()) {
            if (missing.contains(entry.getKey()) || slot >= 26) {
                continue;
            }
            int held = CustomItems.count(player, entry.getKey());
            var icon = icon(entry.getKey(), List.of(
                    messages.get("pawnshop.sell-price", "price", Won.format(entry.getValue())),
                    messages.get("pawnshop.sell-held", "count", held, "total", Won.format(held * entry.getValue())),
                    messages.get("pawnshop.sell-guide")));
            menu.inventory.setItem(slot, icon);
            menu.actions.put(slot++, new Action(entry.getKey(), -1, null));
        }
    }

    private void fillCash(Player player, Menu menu) {
        var contents = player.getInventory().getStorageContents();
        int slot = 0;
        for (int i = 0; i < contents.length && slot < 53; i++) {
            var stack = contents[i];
            String kind = CustomItems.id(stack);
            var cash = desk.rules().cash().get(kind);
            if (cash == null) {
                continue;
            }
            var data = stack.getItemMeta().getPersistentDataContainer();
            Long principal = data.get(principalKey, PersistentDataType.LONG);
            String id = data.get(bundleKey, PersistentDataType.STRING);
            List<Component> lore = principal == null || id == null
                    ? List.of(messages.get("pawnshop.cash-unrolled", "count", stack.getAmount()))
                    : List.of(messages.get("pawnshop.cash-principal", "principal", principal, "fee", cash.fee(principal),
                            "paid", cash.payout(principal)), messages.get("pawnshop.cash-guide"));
            var icon = stack.clone();
            icon.setAmount(1);
            icon.editMeta(meta -> meta.lore(lore.stream().map(line -> line.decoration(TextDecoration.ITALIC, false)).toList()));
            menu.inventory.setItem(slot, icon);
            menu.actions.put(slot++, new Action(kind, i, principal == null ? null : id));
        }
        if (slot == 0) {
            menu.inventory.setItem(22, button(Material.BARRIER, "pawnshop.cash-none"));
        }
    }

    private void fillBuy(Menu menu) {
        var rules = appraising.appraisal();
        if (rules == null || missing.contains(rules.magnifierItem())) {
            menu.inventory.setItem(SLOT_MAGNIFIER, button(Material.BARRIER, "pawnshop.buy-unavailable"));
        } else {
            var shop = rules.shop();
            menu.inventory.setItem(SLOT_MAGNIFIER, icon(rules.magnifierItem(), shop.amount(), List.of(
                    messages.get("pawnshop.buy-magnifier", "count", shop.amount(), "price", Won.format(shop.price())),
                    messages.get("pawnshop.buy-guide"))));
            menu.actions.put(SLOT_MAGNIFIER, new Action(rules.magnifierItem(), -1, null));
        }
        var config = appraising.sessions().license().get();
        var license = config.map(ProfessionConfig::certificateItem).orElse(null);
        var offer = config.flatMap(ProfessionConfig::purchase);
        if (license == null || missing.contains(license) || offer.isEmpty()) {
            menu.inventory.setItem(SLOT_LICENSE, button(Material.BARRIER, "pawnshop.buy-license-unavailable"));
            return;
        }
        var purchase = offer.get();
        var materials = new ArrayList<String>();
        purchase.materials().forEach((id, count) -> materials.add(CustomItems.displayName(id) + " " + count + "개"));
        menu.inventory.setItem(SLOT_LICENSE, icon(license, 1, List.of(
                messages.get("pawnshop.buy-license-price", "price", Won.format(purchase.price())),
                messages.get("pawnshop.buy-license-materials", "materials", String.join(", ", materials)),
                messages.get("pawnshop.buy-license-terms"),
                messages.get("pawnshop.buy-license-slots"),
                messages.get("pawnshop.buy-license-guide"))));
        menu.actions.put(SLOT_LICENSE, new Action(license, -1, null));
    }

    private ItemStack icon(String id, List<Component> lore) {
        return icon(id, 1, lore);
    }

    private ItemStack icon(String id, int amount, List<Component> lore) {
        ItemStack item;
        try {
            item = CustomItems.create(id, amount);
        } catch (RuntimeException e) {
            item = new ItemStack(Material.PAPER);
        }
        item.editMeta(meta -> meta.lore(lore.stream().map(line -> line.decoration(TextDecoration.ITALIC, false)).toList()));
        return item;
    }

    private ItemStack button(Material material, String key, Object... values) {
        var item = new ItemStack(material);
        item.editMeta(meta -> meta.displayName(messages.get(key, values).decoration(TextDecoration.ITALIC, false)));
        return item;
    }

    private static ItemStack lored(ItemStack item, List<Component> lore) {
        item.editMeta(meta -> meta.lore(lore.stream().map(line -> line.decoration(TextDecoration.ITALIC, false)).toList()));
        return item;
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
        if (!(event.getWhoClicked() instanceof Player player) || event.getClickedInventory() != menu.inventory) {
            return;
        }
        int slot = event.getRawSlot();
        if (menu.page != Page.MAIN && slot == menu.inventory.getSize() - 1) {
            open(player, Page.MAIN);
            return;
        }
        if (menu.page == Page.MAIN) {
            switch (slot) {
                case SLOT_SELL -> open(player, Page.SELL);
                case SLOT_CASH -> open(player, Page.CASH);
                case SLOT_APPRAISE -> {
                    if (sessions == null) {
                        player.sendMessage(messages.get("appraisal.unavailable"));
                    } else {
                        sessions.openProxy(player);
                    }
                }
                case SLOT_BUY -> open(player, Page.BUY);
                default -> { }
            }
            return;
        }
        var action = menu.actions.get(slot);
        if (action == null) {
            return;
        }
        if (!enabled) {
            player.sendMessage(messages.get("pawnshop.disabled"));
            return;
        }
        if (!gate.accepting()) {
            player.sendMessage(gate.refusal());
            return;
        }
        switch (menu.page) {
            case SELL -> sell(player, action.item(), event.isShiftClick());
            case CASH -> exchange(player, action);
            case BUY -> {
                if (slot == SLOT_LICENSE) {
                    // 전문 라이센스 공통 구매 절차 (슬롯·재료·결제 확인). 결과는 명령이 알린다.
                    player.closeInventory();
                    player.performCommand(LICENSE_COMMAND);
                } else {
                    buyMagnifier(player);
                }
                return;
            }
            default -> { }
        }
        // 결과를 반영한 화면으로 다시 그린다 (같은 칸을 연달아 눌러도 지난 화면 기준으로 처리하지 않는다)
        open(player, menu.page);
    }

    // ---------------------------------------------------------------- 거래

    /** 단일 지급 경로: 발행(Vault 입금, 개발자 답변 15). 입금은 반환 시점에 MeowEco DB에 커밋된다. */
    private PawnDesk.Payout pay(Player player, String what) {
        return new PawnDesk.Payout() {
            @Override
            public boolean pay(long amount) {
                var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
                if (registration == null) {
                    return false;
                }
                var ticket = kr.shkworld.shktown.service.bank.LedgerHook.of(plugin).begin(player.getUniqueId());
                net.milkbowl.vault.economy.EconomyResponse response;
                try {
                    response = registration.getProvider().depositPlayer(player, amount);
                } catch (RuntimeException e) {
                    ticket.abandon();
                    throw e;
                }
                if (!response.transactionSuccess()) {
                    ticket.abandon();
                    plugin.getLogger().warning("[전당포] 지급 실패(회수하지 않음): player=" + player.getUniqueId() + ", " + what
                            + ", amount=" + amount + ", " + response.errorMessage);
                    return false;
                }
                ticket.record(kr.shkworld.shktown.core.bank.LedgerKind.PAWN_SELL, java.math.BigDecimal.valueOf(amount), null, what);
                return true;
            }

            @Override
            public void refund(long amount) {
                var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
                boolean reverted = registration != null && kr.shkworld.shktown.service.bank.LedgerHook.of(plugin).move(player.getUniqueId(),
                        kr.shkworld.shktown.core.bank.LedgerKind.PAWN_SELL, -amount, null, what + " 취소",
                        () -> registration.getProvider().withdrawPlayer(player, amount).transactionSuccess());
                if (!reverted) {
                    plugin.getLogger().severe("[전당포] 회수 실패 뒤 지급 되돌리기 실패(수동 확인 필요): player="
                            + player.getUniqueId() + ", " + what + ", amount=" + amount);
                } else {
                    plugin.getLogger().warning("[전당포] 회수 실패로 지급을 되돌림: player=" + player.getUniqueId() + ", " + what);
                }
            }
        };
    }

    private PawnDesk.Holdings holdings(Player player) {
        return new PawnDesk.Holdings() {
            @Override
            public int count(String item) {
                return CustomItems.count(player, item);
            }

            @Override
            public boolean take(String item, int amount) {
                if (CustomItems.count(player, item) < amount) {
                    return false;
                }
                CustomItems.take(player, new HashMap<>(Map.of(item, amount)));
                player.saveData();
                return true;
            }
        };
    }

    private void sell(Player player, String item, boolean all) {
        int amount = all ? CustomItems.count(player, item) : 1;
        var result = desk.sell(holdings(player), pay(player, "sell " + item), item, Math.max(1, amount));
        if (result instanceof Result.Sold sold) {
            plugin.getLogger().info("[전당포] 판매: player=" + player.getUniqueId() + ", item=" + item + ", count="
                    + sold.amount() + ", paid=" + sold.total());
            player.sendMessage(messages.get("pawnshop.sold", "item", CustomItems.displayName(item), "count", sold.amount(),
                    "paid", sold.total()));
        } else {
            refused(player, (Result.Refused) result);
        }
    }

    private void exchange(Player player, Action action) {
        if (exchangeUnavailable()) {
            player.sendMessage(messages.get("pawnshop.cash-unavailable"));
            return;
        }
        var inventory = player.getInventory();
        var stack = inventory.getItem(action.slot());
        // 화면을 연 뒤 그 칸이 바뀌었으면 처리하지 않는다
        if (!action.item().equals(CustomItems.id(stack))) {
            refused(player, Result.Refused.GONE);
            return;
        }
        var data = stack.getItemMeta().getPersistentDataContainer();
        String recordedId = data.get(bundleKey, PersistentDataType.STRING);
        Long recordedPrincipal = data.get(principalKey, PersistentDataType.LONG);
        if (!Objects.equals(recordedId, action.bundleId())) {
            refused(player, Result.Refused.GONE);
            return;
        }
        // 고유 ID·원금이 없는 현금다발(CraftEngine 지급 명령 등으로 만든 것)은 교환하지 않는다 (QA P-5: 같은 아이템의 복제품을
        // 구별할 수 없어 매번 새로 추첨·지급하게 된다). 정상 획득 경로는 발급 때 ID와 원금을 기록한다(stampedCash).
        if (recordedId == null || recordedPrincipal == null) {
            player.sendMessage(messages.get("pawnshop.cash-unregistered"));
            return;
        }
        String bundleId = recordedId;
        long principal = recordedPrincipal;
        var single = stack.clone();
        single.setAmount(1);
        int slot = action.slot();
        var bundle = new PawnDesk.Bundle() {
            @Override
            public boolean present() {
                var current = inventory.getItem(slot);
                return current != null && current.isSimilar(single);
            }

            @Override
            public boolean take() {
                var current = inventory.getItem(slot);
                if (current == null || !current.isSimilar(single)) {
                    return false;
                }
                if (current.getAmount() == 1) {
                    inventory.clear(slot);
                } else {
                    current.setAmount(current.getAmount() - 1);
                    inventory.setItem(slot, current);
                }
                player.saveData();
                return true;
            }
        };
        var result = desk.exchange(action.item(), bundleId, principal, bundle, pay(player, "cash " + bundleId));
        if (result instanceof Result.Exchanged done) {
            plugin.getLogger().info("[전당포] 뒷거래: player=" + player.getUniqueId() + ", item=" + action.item()
                    + ", bundle=" + bundleId + ", principal=" + done.principal() + ", paid=" + done.paid());
            player.sendMessage(messages.get("pawnshop.exchanged", "principal", done.principal(), "fee", done.fee(),
                    "paid", done.paid()));
            long at = System.currentTimeMillis();
            var playerId = player.getUniqueId();
            tasks.run(playerId, connection -> exchanges.record(connection, bundleId, playerId, action.item(),
                            done.principal(), done.paid(), at),
                    inserted -> {
                        if (!inserted) {
                            plugin.getLogger().warning("[전당포] 이미 기록된 현금다발이 교환됨(복제 의심): player=" + playerId
                                    + ", bundle=" + bundleId);
                        }
                    },
                    () -> plugin.getLogger().severe("[전당포] 교환 기록 저장 실패(재기동 뒤 복제품 거절 불가): bundle=" + bundleId));
        } else {
            if (result == Result.Refused.ALREADY_EXCHANGED || result == Result.Refused.UNKNOWN_PRINCIPAL) {
                plugin.getLogger().warning("[전당포] 교환 거절(" + result + "): player=" + player.getUniqueId()
                        + ", bundle=" + bundleId + ", principal=" + principal);
            }
            refused(player, (Result.Refused) result);
        }
    }

    /**
     * 감정 성공 보상 지급 (감정 진행이 부른다). 나온 현금다발은 얻을 때 원금을 한 번 정해 기록한다 (전당포 기획서 다):
     * 고유 ID가 있어 뒷거래의 복제 방지를 받는다. 지급한 것의 표시 목록을 돌려준다. 저장은 호출자가 한다.
     */
    List<String> give(Player player, Map<String, Integer> contents) {
        var got = new ArrayList<String>();
        contents.forEach((id, count) -> {
            if (desk.rules().cash().containsKey(id)) {
                for (int i = 0; i < count; i++) {
                    CustomItems.give(player, stampedCash(id));
                }
            } else {
                CustomItems.give(player, CustomItems.create(id, count));
            }
            got.add(CustomItems.displayName(id) + " " + count + "개");
        });
        return got;
    }

    /** 감정용 돋보기 묶음 구매 (전당포 기획서 12-18 3.마). 영수증 결제: 출금 → 지급 → 확정, 지급 실패면 환불. */
    private void buyMagnifier(Player player) {
        var rules = appraising.appraisal();
        if (rules == null || missing.contains(rules.magnifierItem()) || !ItemPurchases.usable(purchases)) {
            player.sendMessage(messages.get("common.purchase-unavailable"));
            return;
        }
        var shop = rules.shop();
        var item = rules.magnifierItem();
        if (!CustomItems.canReceive(player, CustomItems.create(item, shop.amount()))) {
            player.sendMessage(messages.get("pawnshop.buy-no-space"));
            return;
        }
        var request = new ItemPurchaseService.Request(player.getUniqueId(), "pawn:magnifier", item, shop.amount(),
                java.math.BigDecimal.valueOf(shop.price()), appraising.sessions().currency());
        purchases.buy(player, request, () -> {
            CustomItems.give(player, CustomItems.create(item, shop.amount()));
            player.saveData();
        }, outcome -> {
            if (!player.isOnline()) {
                return;
            }
            switch (outcome) {
                case CONFIRMED -> {
                    plugin.getLogger().info("[전당포] 돋보기 구매: player=" + player.getUniqueId() + ", count=" + shop.amount()
                            + ", price=" + shop.price());
                    player.sendMessage(messages.get("pawnshop.bought", "item", CustomItems.displayName(item),
                            "count", shop.amount(), "price", Won.format(shop.price())));
                }
                case CANCELLED -> player.sendMessage(messages.get("pawnshop.buy-insufficient", "price", Won.format(shop.price())));
                case HELD -> player.sendMessage(messages.get("common.purchase-held"));
                case DUPLICATE -> player.sendMessage(messages.get("common.busy"));
                case RECORD_FAILED -> player.sendMessage(messages.get("common.purchase-record-failed"));
                case UNAVAILABLE -> player.sendMessage(messages.get("common.purchase-unavailable"));
            }
        });
    }

    /** 원금을 추첨해 기록한 현금다발 1개. 고유 ID가 있어 서로 겹치지 않는다. */
    ItemStack stampedCash(String kind) {
        long principal = desk.rules().cash().get(kind).roll(ThreadLocalRandom.current());
        var item = CustomItems.create(kind, 1);
        item.editMeta(meta -> {
            meta.getPersistentDataContainer().set(principalKey, PersistentDataType.LONG, principal);
            meta.getPersistentDataContainer().set(bundleKey, PersistentDataType.STRING, UUID.randomUUID().toString());
            var lore = new ArrayList<Component>(meta.hasLore() ? Objects.requireNonNull(meta.lore()) : List.of());
            lore.add(messages.get("pawnshop.cash-lore", "principal", principal).decoration(TextDecoration.ITALIC, false));
            meta.lore(lore);
        });
        return item;
    }

    private void refused(Player player, Result.Refused reason) {
        player.sendMessage(messages.get("pawnshop.refused-" + reason.name().toLowerCase(java.util.Locale.ROOT).replace('_', '-')));
    }

    private boolean exchangeUnavailable() {
        return tasks == null || !exchangesLoaded;
    }
}
