package kr.shkworld.shktown.listener.pawn;

import kr.shkworld.shktown.core.common.Won;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.pawn.PawnDesk;
import kr.shkworld.shktown.core.pawn.PawnAccess;
import kr.shkworld.shktown.core.pawn.PawnBoard;
import kr.shkworld.shktown.core.pawn.PawnScreenSettings;
import kr.shkworld.shktown.config.profession.ProfessionConfig;
import kr.shkworld.shktown.core.pawn.AppraisalRules;
import kr.shkworld.shktown.core.pawn.PawnRules;
import kr.shkworld.shktown.service.economy.ItemPurchaseService;
import kr.shkworld.shktown.service.economy.ItemPurchases;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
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
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 전당포 NPC 화면 (전당포 시스템 기획서 12-18 개정, 확정): 판매(정상 도난품 고정가)·뒷거래(현금다발 80%)·대리 감정
 * ({@link AppraisalSessions})·구매(감정용 돋보기 묶음, 감정 라이센스 [임시]). 12-18 개정 전의 무료 개봉은 대리 감정으로 대체됐다.
 * {@code /shkpawn open <플레이어>}는 콘솔·운영진 전용이다 (전당포 NPC가 실행). {@code pawnshop.enabled}가 false면 열지 않는다.
 *
 * <p>화면은 두 가지다 ({@code pawnshop.screen}): 이 클래스의 상자 화면(기본)과 Glyphwork 화면({@code shkui open}). Glyphwork 화면은
 * 판매·교환·개봉을 플레이어 명령({@link PawnCommand})으로 보내고 값은 PlaceholderAPI({@link #placeholder})로 읽는다.
 * 어느 쪽이든 거래는 {@link PawnService} 한 길을 쓴다: 메인 스레드에서 한 번에 끝나고, 입금 → 회수, 회수 실패 시 입금 되돌림
 * ({@link kr.shkworld.shktown.core.pawn.PawnDesk}). 지급은 Vault 입금(발행) 한 곳이다.
 */
public final class Pawnshop implements Listener, CommandExecutor {
    public static final String ADMIN = "shktown.pawnshop.admin";
    /** 돋보기 묶음 구매의 거래 유형 = 국고 수입원 이름 (장부 종류는 PAWN_BUY). */
    public static final String MAGNIFIER_TX_TYPE = "PAWN_MAGNIFIER";
    /** 감정 라이센스 구매 명령 (전문 라이센스 공통 절차). */
    private static final String LICENSE_COMMAND = "감정 라이센스구매";

    /** {@code %shktown_pawn_magnifier_count|price%} */
    private static final String MAGNIFIER_VALUES = "pawn_magnifier_";

    private enum Page { MAIN, SELL, CASH, BUY }

    /**
     * 감정·구매에 필요한 것. {@code appraisal}이 null이면(설정 오류) 대리 감정·구매를 끈다.
     *
     * @param purchases 돋보기 구매 (없으면 구매 불가). 감정 라이센스·자격증 아이템은 {@code sessions.license()}(appraisal.yml)
     */
    public record Appraising(AppraisalRules appraisal, AppraisalSessions.Services sessions, ItemPurchaseService purchases) {
        public static final Appraising NONE = new Appraising(null, AppraisalSessions.Services.NONE, null);
    }

    /** 화면 값 스냅샷을 다시 읽기 전까지 (밀리초). 화면이 틱마다 값을 읽어도 가방을 자주 훑지 않는다. */
    private static final long BOARD_TTL_MILLIS = 500;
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
    private boolean enabled;
    private final PawnService service;
    private final PawnDesk desk;
    /** 교환 기록·감정·구매가 쓰는 DB 실행기 (database가 없으면 null). */
    private final javax.sql.DataSource database;
    private kr.shkworld.shktown.task.PlayerTasks tasks;
    private volatile Appraising appraising;
    private AppraisalSessions sessions;
    private ItemPurchases purchases;
    private kr.shkworld.shktown.service.alpha.PlayEvents events = kr.shkworld.shktown.service.alpha.PlayEvents.NONE;
    private PawnScreenSettings screen = PawnScreenSettings.DEFAULTS;
    private volatile PawnAccess access;
    private java.util.function.Predicate<org.bukkit.entity.Player> helpless = player -> false;
    private kr.shkworld.shktown.core.vitals.BuffLookup buffs = kr.shkworld.shktown.core.vitals.BuffLookup.NONE;
    private volatile PawnBoard board;

    /** 알파 플레이 이벤트 (감정 결과·취소). {@link #enable()} 전에 지정한다. */
    public void playEvents(kr.shkworld.shktown.service.alpha.PlayEvents events) {
        this.events = events == null ? kr.shkworld.shktown.service.alpha.PlayEvents.NONE : events;
    }

    /** 기절했거나 무방비, 체포 상태인 사람. 도난품을 팔거나 열어 압수를 피하지 못한다 (CIVIL-REQ-032). {@link #enable()} 전에 지정한다. */
    public void helpless(java.util.function.Predicate<org.bukkit.entity.Player> helpless) {
        this.helpless = helpless;
    }

    /** 직접 감정에 적용할 버프. {@link #enable()} 전에 지정한다. */
    public void buffs(kr.shkworld.shktown.core.vitals.BuffLookup buffs) {
        this.buffs = buffs == null ? kr.shkworld.shktown.core.vitals.BuffLookup.NONE : buffs;
    }

    /** 화면 종류와 플레이어 명령 사용 조건 (config.yml pawnshop). {@link #enable()} 전에 지정한다. */
    public void screen(PawnScreenSettings screen) {
        this.screen = screen == null ? PawnScreenSettings.DEFAULTS : screen;
    }

    public Pawnshop(JavaPlugin plugin, Messages messages, ServiceGate gate, boolean enabled, PawnRules rules,
                    javax.sql.DataSource database, Appraising appraising) {
        this.appraising = appraising;
        this.database = database;
        this.plugin = plugin;
        this.messages = messages;
        this.gate = gate;
        this.enabled = enabled;
        this.service = new PawnService(plugin, messages, gate, enabled, rules);
        this.desk = service.desk();
    }

    /**
     * 전당포 화면 값 ({@code %shktown_pawn_*%}). 어느 스레드에서 불러도 안전하다 ({@link PawnBoard}). 켜기 전에는 빈 값.
     * PlaceholderAPI 연결({@code extend})에 그대로 넘긴다.
     */
    public String placeholder(org.bukkit.OfflinePlayer player, String params) {
        var current = board;
        if (current == null || player == null) {
            return "";
        }
        return params.startsWith(MAGNIFIER_VALUES) ? magnifierValue(params.substring(MAGNIFIER_VALUES.length()))
                : current.value(player.getUniqueId(), params);
    }

    /** 돋보기 묶음 구매 값: {@code count}(묶음 개수), {@code price}(쉼표 서식, 원 제외). 살 수 없으면 빈 값. */
    private String magnifierValue(String field) {
        var rules = appraising.appraisal();
        if (rules == null) {
            return "";
        }
        return switch (field) {
            case "count" -> String.valueOf(rules.shop().amount());
            case "price" -> Won.format(rules.shop().price());
            default -> "";
        };
    }

    public void enable() {
        access = new PawnAccess(screen.sessionSeconds() * 1000, screen.radius());
        board = new PawnBoard(desk.rules(), service::snapshot, plugin.getServer()::isPrimaryThread,
                task -> plugin.getServer().getScheduler().runTask(plugin, task), System::currentTimeMillis, BOARD_TTL_MILLIS);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        Objects.requireNonNull(plugin.getCommand("shkpawn"), "plugin.yml에 없는 명령: shkpawn").setExecutor(this);
        new PawnCommand(plugin, messages, service, access, () -> sessions, helpless, new PawnCommand.Purchases() {
            @Override
            public void magnifier(Player player) {
                buyMagnifier(player);
            }

            @Override
            public void license(Player player) {
                buyLicense(player);
            }
        }).register();
        var rules = desk.rules();
        tasks = service.load(database);
        if (appraising.appraisal() != null) {
            startAppraisal();
        } else {
            plugin.getLogger().warning("[전당포] 감정 설정(pawnshop.yml appraisal)이 없어 대리 감정·구매를 막습니다.");
        }
        CustomItems.afterItemsLoaded(plugin, rules.prices().keySet().iterator().next(), this::checkItems);
        plugin.getLogger().info("[전당포] " + (enabled ? "켜짐" : "꺼짐(pawnshop.enabled: false)") + ", 화면 "
                + (screen.glyphwork() ? "glyphwork(" + screen.menu() + ")" : "상자") + ", 판매 "
                + rules.prices().size() + "종, 현금다발 " + rules.cash().size() + "종, 감정 " + rules.appraisals().size() + "종");
    }

    private void startAppraisal() {
        sessions = new AppraisalSessions(plugin, messages, gate, () -> enabled,
                new AppraisalSessions.Terms(desk.rules(), appraising.appraisal()),
                id -> !service.missing().contains(id), service::give, tasks, appraising.sessions(),
                player -> open(player, Page.MAIN));
        sessions.playEvents(events);
        sessions.buffs(buffs);
        sessions.enable();
        if (tasks != null && appraising.purchases() != null) {
            purchases = new ItemPurchases(plugin, tasks, appraising.purchases());
        }
    }

    /** 설정에 적힌 아이템이 CraftEngine에 있는지 확인한다 (아이템 로드 뒤, 메인 스레드). */
    private void checkItems() {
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
        // 감정 라이센스 설정은 직업 초기화 뒤에 생기므로 아이템 로드 시점에 더한다
        appraising.sessions().license().get().ifPresent(config -> ids.add(config.certificateItem()));
        service.missing().clear();
        for (var id : ids) {
            try {
                CustomItems.create(id, 1);
            } catch (RuntimeException e) {
                service.missing().add(id);
            }
        }
        if (!service.missing().isEmpty()) {
            plugin.getLogger().warning("[전당포] CraftEngine에 없는 아이템: " + service.missing()
                    + " (판매 품목은 빠지고, 이 아이템이 나오는 감정은 꺼집니다)");
        }
    }

    /**
     * 다시 읽은 pawnshop.yml로 바꾼다. 열려 있는 전당포 상자 화면은 닫아 옛 가격을 보고 거래하지 않게 하고, 감정 화면은 열 때의
     * 감정료·확률로 끝낸다.
     */
    public void reload(PawnRules rules, AppraisalRules appraisal) {
        desk.rules(rules);
        board.rules(rules);
        appraising = new Appraising(appraisal, appraising.sessions(), appraising.purchases());
        if (sessions == null) {
            startAppraisal();
        } else {
            sessions.terms(new AppraisalSessions.Terms(rules, appraisal));
        }
        checkItems();
        closeMenus();
    }

    /** 다시 읽은 config.yml pawnshop 값으로 바꾼다. */
    public void reload(boolean enabled, PawnScreenSettings screen) {
        this.enabled = enabled;
        service.enabled(enabled);
        this.screen = screen;
        access.limits(screen.sessionSeconds() * 1000, screen.radius());
        if (!enabled) {
            closeMenus();
        }
    }

    private void closeMenus() {
        for (var player : plugin.getServer().getOnlinePlayers()) {
            if (player.getOpenInventory().getTopInventory().getHolder() instanceof Menu) {
                player.closeInventory();
            }
        }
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
            messages.send(player, "pawnshop.disabled");
        } else {
            openFor(player);
        }
        return true;
    }

    /**
     * NPC가 부른 열기. 플레이어 명령({@link PawnCommand})을 쓸 수 있는 세션이 이때 시작된다. 화면 종류는 설정을 따른다:
     * Glyphwork 화면은 {@code shkui open}으로 열고, 그 명령이 없거나 연결 전이면 상자 화면으로 연다.
     */
    private void openFor(Player player) {
        var at = player.getLocation();
        access.opened(player.getUniqueId(), new PawnAccess.Spot(at.getWorld().getName(), at.getX(), at.getY(), at.getZ()),
                System.currentTimeMillis());
        if (screen.glyphwork()) {
            var ui = plugin.getServer().getPluginCommand("shkui");
            if (ui != null && ui.getExecutor() != plugin) { // 연결 전에는 Bukkit이 플러그인을 실행기로 돌려준다
                plugin.getServer().dispatchCommand(plugin.getServer().getConsoleSender(),
                        "shkui open " + screen.menu() + " " + player.getName());
                return;
            }
            plugin.getLogger().warning("[전당포] shkui 명령이 연결되지 않아 상자 화면으로 엽니다(pawnshop.screen: glyphwork).");
        }
        open(player, Page.MAIN);
    }

    @EventHandler
    public void onQuit(org.bukkit.event.player.PlayerQuitEvent event) {
        var id = event.getPlayer().getUniqueId();
        access.forget(id);
        board.forget(id);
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
            if (service.missing().contains(entry.getKey()) || slot >= 26) {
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
            Long principal = service.principalOf(stack);
            String id = service.bundleIdOf(stack);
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
        if (rules == null || service.missing().contains(rules.magnifierItem())) {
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
        if (license == null || service.missing().contains(license) || offer.isEmpty()) {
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
                        messages.send(player, "appraisal.unavailable");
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
        if (helpless.test(player)) {
            messages.send(player, "pawnshop.cmd-helpless");
            return;
        }
        if (service.refuseIfClosed(player)) {
            return;
        }
        switch (menu.page) {
            case SELL -> service.sell(player, action.item(), event.isShiftClick());
            case CASH -> exchange(player, action);
            case BUY -> {
                if (slot == SLOT_LICENSE) {
                    player.closeInventory();
                    buyLicense(player);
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

    /** 현금다발 교환. 다발은 고유 ID로만 고르므로 화면을 연 뒤 칸이 바뀌어도 다른 다발이 교환되지 않는다 ({@link PawnService#exchange}). */
    private void exchange(Player player, Action action) {
        if (action.bundleId() == null) {
            // 고유 ID·원금이 없는 현금다발(CraftEngine 지급 명령 등으로 만든 것)은 교환하지 않는다 (QA P-5: 같은 아이템의 복제품을
            // 구별할 수 없다). 정상 획득 경로는 발급 때 ID와 원금을 기록한다.
            messages.send(player, "pawnshop.cash-unregistered");
            return;
        }
        service.exchange(player, action.bundleId());
    }

    /** 전문 라이센스 공통 구매 절차 (슬롯·재료·결제 확인). 결과는 그 명령이 알린다. */
    private void buyLicense(Player player) {
        plugin.getServer().dispatchCommand(plugin.getServer().getConsoleSender(),
                "shknpc " + player.getName() + " " + LICENSE_COMMAND);
    }

    /** 감정용 돋보기 묶음 구매 (전당포 기획서 12-18 3.마). 영수증 결제: 출금 → 지급 → 확정, 지급 실패면 환불. */
    private void buyMagnifier(Player player) {
        var rules = appraising.appraisal();
        if (rules == null || service.missing().contains(rules.magnifierItem()) || !ItemPurchases.usable(purchases)) {
            messages.send(player, "common.purchase-unavailable");
            return;
        }
        var shop = rules.shop();
        var item = rules.magnifierItem();
        if (!CustomItems.canReceive(player, CustomItems.create(item, shop.amount()))) {
            messages.send(player, "pawnshop.buy-no-space");
            return;
        }
        var request = new ItemPurchaseService.Request(player.getUniqueId(), "pawn:magnifier", item, shop.amount(),
                java.math.BigDecimal.valueOf(shop.price()), appraising.sessions().currency());
        purchases.buy(player, request, () -> {
            CustomItems.give(player, CustomItems.create(item, shop.amount()));
            player.saveData();
        }, (outcome, txId) -> {
            if (!player.isOnline()) {
                return;
            }
            switch (outcome) {
                case CONFIRMED -> {
                    plugin.getLogger().info("[전당포] 돋보기 구매: player=" + player.getUniqueId() + ", count=" + shop.amount()
                            + ", price=" + shop.price());
                    messages.send(player, "pawnshop.bought", "item", CustomItems.displayName(item),
                            "count", shop.amount(), "price", Won.format(shop.price()));
                }
                case CANCELLED -> messages.send(player, "pawnshop.buy-insufficient", "price", Won.format(shop.price()));
                case HELD -> messages.tellPayment(player, txId, "common.purchase-held");
                case DUPLICATE -> messages.send(player, "common.busy");
                case RECORD_FAILED -> messages.tellPayment(player, txId, "common.purchase-record-failed");
                case UNAVAILABLE -> messages.send(player, "common.purchase-unavailable");
            }
        });
    }
}
