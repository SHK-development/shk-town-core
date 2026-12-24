package kr.shkworld.shktown.listener.cityhall;

import kr.shkworld.shktown.core.cityhall.HelpRequests;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.permissions.Permissible;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * 시청 도움 요청과 이동권 (POLICIES-POL-053). 시민이 {@code /시청도움}으로 목록에 등록하고, 근무 중 직원이 [시청] 이동권을
 * 우클릭하면 요청자 머리 목록이 열린다. 머리를 <b>좌클릭</b>하면 그 유저에게 순간이동하고 이동권 1장이 소모된다
 * (POLICIES-POL-081: 기획서대로 좌클릭, 12-16 개발자 답변 17로 POL-053의 우클릭 대체를 되돌림).
 * <p>
 * 보류(D15 공무직 출퇴근 미정): "근무 중" 판정은 {@code onDuty}로 받는다. 지금은 설정의 권한 노드로 임시 판정하며 기본값은
 * 기능 전체 꺼짐이다. 이동권의 거래·보관 금지와 퇴근 시 소멸도 출퇴근 구현과 함께 붙인다.
 * <p>
 * 목록 (POLICIES-POL-090 OPEN-029): 오래된 요청부터, 1인 1건, 최대 {@code max-requests}(50)건, 한 쪽에 {@link #PAGE}명씩
 * 쪽을 넘긴다(아래 줄: 이전·쪽 표시·다음).
 */
public final class CityHallHelp implements Listener {
    private static final int SIZE = 54;
    /** 한 쪽의 머리 칸 수 (위 다섯 줄). 아래 줄은 쪽 넘김. */
    static final int PAGE = 45;
    private static final int PREV = 45;
    private static final int INFO = 49;
    private static final int NEXT = 53;

    /**
     * @param ticketItem    [시청] 이동권 CraftEngine ID
     * @param removeOnVisit 직원이 찾아가면 요청을 목록에서 지운다
     * @param maxRequests   목록 최대 건수 (POL-090 OPEN-029: 50)
     */
    public record Settings(boolean enabled, String ticketItem, String staffPermission, boolean removeOnVisit,
                           int maxRequests) {
        private static final String STAFF_PERMISSION = "shktown.civil.cityhall.duty";

        /** config.yml {@code cityhall}. 없으면 꺼진 상태의 기본값. */
        public static Settings parse(ConfigurationSection config) {
            int max = config.getInt("cityhall.max-requests", HelpRequests.DEFAULT_MAX);
            if (max < 1) {
                throw new IllegalArgumentException("cityhall.max-requests는 1 이상이어야 합니다: " + max);
            }
            return new Settings(config.getBoolean("cityhall.enabled", false),
                    config.getString("cityhall.ticket-item", "shktown:cityhall_travel_ticket"), staffPermission(config),
                    config.getBoolean("cityhall.remove-on-visit", true), max);
        }

        static String staffPermission(ConfigurationSection config) {
            return config.getString("cityhall.staff-permission", STAFF_PERMISSION);
        }
    }

    private final JavaPlugin plugin;
    private final Messages messages;
    private volatile Settings settings;
    private final Predicate<Player> onDuty;
    private final HelpRequests requests;

    /**
     * 근무 중인 시청 공무원 판정: 권한 노드가 명시적으로 켜진 플레이어만 센다. 이 노드는 plugin.yml에 없어 Bukkit 기본값이 op
     * 허용이므로, {@code hasPermission}만 보면 공무직이 아닌 op도 근무 공무원으로 세어진다(QA 2026-12-17, CITYHALL AC-003).
     * 공무직 근무 세션(CivilService)과 LuckPerms 지정은 노드를 명시적으로 설정한다.
     */
    public static <T extends Permissible> Predicate<T> staffOnDuty(String node) {
        return player -> player.isPermissionSet(node) && player.hasPermission(node);
    }

    /**
     * config.yml {@code cityhall.staff-permission}을 쓸 때마다 읽는다 (설정을 다시 읽으면 바로 따라간다). LuckPerms에서 {@code *}를
     * 받은 운영자는 노드가 켜져 보이므로, 실제로 임명되어 근무 중인지({@code working})도 본다.
     */
    public static Predicate<Player> staffOnDuty(JavaPlugin plugin, Predicate<UUID> working) {
        return player -> working.test(player.getUniqueId())
                && CityHallHelp.<Player>staffOnDuty(Settings.staffPermission(plugin.getConfig())).test(player);
    }

    public CityHallHelp(JavaPlugin plugin, Messages messages, Settings settings, Predicate<Player> onDuty) {
        this.plugin = plugin;
        this.messages = messages;
        this.settings = settings;
        this.onDuty = onDuty;
        this.requests = new HelpRequests(settings.maxRequests());
    }

    public void enable() {
        Objects.requireNonNull(plugin.getCommand("시청도움"), "plugin.yml에 없는 명령: 시청도움").setExecutor(new HelpCommand());
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    /** 등록된 요청은 그대로 두고 설정만 바꾼다. 메인 스레드. */
    public void reload(Settings next) {
        requests.max(next.maxRequests());
        settings = next;
    }

    public HelpRequests requests() {
        return requests;
    }

    private final class HelpCommand implements CommandExecutor {
        @Override
        public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
            if (!(sender instanceof Player player)) {
                messages.send(sender, "common.player-only");
                return true;
            }
            if (!settings.enabled()) {
                messages.send(player, "cityhall.disabled");
                return true;
            }
            if (args.length == 1 && args[0].equals("취소")) {
                messages.send(player, requests.remove(player.getUniqueId())
                        ? "cityhall.help-cancelled" : "cityhall.help-none");
                return true;
            }
            var result = requests.register(player.getUniqueId(), player.getName(), System.currentTimeMillis());
            if (result instanceof HelpRequests.Registered.Already already) {
                messages.send(player, "cityhall.help-already", "minutes",
                        minutes(already.request().requestedAt()));
                return true;
            }
            if (result instanceof HelpRequests.Registered.Full full) {
                messages.send(player, "cityhall.help-full", "max", full.max());
                return true;
            }
            int alerted = 0;
            for (var online : plugin.getServer().getOnlinePlayers()) {
                if (online != player && onDuty.test(online)) {
                    messages.send(online, "cityhall.help-alert", "player", player.getName());
                    alerted++;
                }
            }
            // 근무 직원이 없으면 "찾아갈 거예요"라고 약속하지 않는다 (POL-114 ④ 알파 공무직 검토 2026-12-21). 요청은 목록에 남는다.
            messages.send(player, alerted > 0 ? "cityhall.help-registered" : "cityhall.help-registered-no-staff");
            return true;
        }
    }

    /**
     * 폰 시청 앱의 시민 쪽 값 (PM 지시 2026-12-17, POL-053 /시청도움 재사용). params 전체 ({@code cityhall_...}):
     * {@code cityhall_enabled}, {@code cityhall_request_active}(true/false), {@code cityhall_request_minutes}(요청 뒤 지난 분),
     * {@code cityhall_request_position}(대기 순번, 1부터), {@code cityhall_request_count}(전체 대기 수),
     * {@code cityhall_staff_online}(근무 중 직원 수). 요청이 없으면 분·순번은 빈 값. 모르는 키는 null. 메인 스레드에서 읽는다.
     */
    public String placeholder(org.bukkit.OfflinePlayer player, String params) {
        var key = params.substring("cityhall_".length());
        var id = player.getUniqueId();
        return switch (key) {
            case "enabled" -> String.valueOf(settings.enabled());
            case "request_active" -> String.valueOf(requests.get(id).isPresent());
            case "request_minutes" -> requests.get(id).map(request -> String.valueOf(minutes(request.requestedAt())))
                    .orElse("");
            case "request_position" -> {
                var list = requests.list();
                for (int i = 0; i < list.size(); i++) {
                    if (list.get(i).playerId().equals(id)) {
                        yield String.valueOf(i + 1);
                    }
                }
                yield "";
            }
            case "request_count" -> String.valueOf(requests.size());
            case "staff_online" -> String.valueOf(plugin.getServer().getOnlinePlayers().stream().filter(onDuty).count());
            default -> null;
        };
    }

    private static long minutes(long since) {
        return Math.max(0, (System.currentTimeMillis() - since) / 60_000);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        requests.remove(event.getPlayer().getUniqueId());
    }

    // ---- 이동권 우클릭 → 요청자 머리 목록 ----

    @EventHandler(priority = EventPriority.HIGH)
    public void onUseTicket(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || event.useItemInHand() == Event.Result.DENY
                || (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK)) {
            return;
        }
        var player = event.getPlayer();
        if (!settings.ticketItem().equals(CustomItems.id(player.getInventory().getItemInMainHand()))) {
            return;
        }
        event.setCancelled(true);
        if (!settings.enabled()) {
            messages.send(player, "cityhall.disabled");
            return;
        }
        if (!onDuty.test(player)) {
            messages.send(player, "cityhall.staff-only");
            return;
        }
        open(player, 0);
    }

    /** 쪽 수 (요청이 없어도 1). */
    static int pages(int count) {
        return Math.max(1, (count + PAGE - 1) / PAGE);
    }

    private void open(Player staff, int requestedPage) {
        var list = requests.list().stream()
                .filter(r -> !r.playerId().equals(staff.getUniqueId()) && plugin.getServer().getPlayer(r.playerId()) != null)
                .toList();
        if (list.isEmpty()) {
            staff.closeInventory();
            messages.send(staff, "cityhall.no-requests");
            return;
        }
        int pages = pages(list.size());
        int page = Math.max(0, Math.min(requestedPage, pages - 1)); // 그사이 요청이 줄었으면 마지막 쪽으로
        var menu = new Menu();
        menu.page = page;
        menu.inventory = plugin.getServer().createInventory(menu, SIZE, messages.get("cityhall.menu-title"));
        var shown = list.subList(page * PAGE, Math.min(list.size(), (page + 1) * PAGE));
        for (int slot = 0; slot < shown.size(); slot++) {
            var request = shown.get(slot);
            menu.slots.add(request.playerId());
            menu.inventory.setItem(slot, head(request));
        }
        if (page > 0) {
            menu.inventory.setItem(PREV, button(Material.ARROW, messages.get("cityhall.page-prev")));
        }
        menu.inventory.setItem(INFO, button(Material.PAPER, messages.get("cityhall.page-info", "page", page + 1,
                "pages", pages, "count", list.size())));
        if (page < pages - 1) {
            menu.inventory.setItem(NEXT, button(Material.ARROW, messages.get("cityhall.page-next")));
        }
        staff.openInventory(menu.inventory);
    }

    private static ItemStack button(Material material, Component name) {
        var item = new ItemStack(material);
        item.editMeta(meta -> meta.displayName(name.decoration(TextDecoration.ITALIC, false)));
        return item;
    }

    private ItemStack head(HelpRequests.Request request) {
        var item = new ItemStack(Material.PLAYER_HEAD);
        item.editMeta(SkullMeta.class, meta -> {
            meta.setOwningPlayer(plugin.getServer().getOfflinePlayer(request.playerId()));
            meta.displayName(Component.text(request.name(), NamedTextColor.YELLOW).decoration(TextDecoration.ITALIC, false));
            meta.lore(List.of(
                    Component.text("요청 " + minutes(request.requestedAt()) + "분 전", NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false),
                    Component.text("좌클릭: 이동 (이동권 1장 소모)", NamedTextColor.GREEN)
                            .decoration(TextDecoration.ITALIC, false)));
        });
        return item;
    }

    private static final class Menu implements InventoryHolder {
        private final List<UUID> slots = new ArrayList<>();
        private Inventory inventory;
        private int page;
        /** 한 화면에서는 이동을 한 번만 예약한다 (같은 틱 연속 우클릭으로 이동권이 두 장 빠지지 않게, QA R-2) */
        private boolean used;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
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
        event.setCancelled(true); // 머리를 꺼내거나 가방 아이템을 넣는 조작은 모두 막는다
        int slot = event.getRawSlot();
        if (!(event.getWhoClicked() instanceof Player staff) || slot < 0) {
            return;
        }
        if ((slot == PREV || slot == NEXT) && event.getCurrentItem() != null && !event.getCurrentItem().isEmpty()) {
            int page = menu.page + (slot == NEXT ? 1 : -1);
            // 화면을 바꾸는 일은 다음 틱에 (클릭 처리 중 인벤토리 열기를 피한다)
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (staff.isOnline()) {
                    open(staff, page);
                }
            });
            return;
        }
        if (slot >= menu.slots.size()) {
            return;
        }
        if (event.getClick() != ClickType.LEFT) {
            // POL-081: 이동은 좌클릭 (Shift·우클릭 등 다른 클릭은 안내만, used 플래그를 쓰지 않는다)
            messages.send(staff, "cityhall.click-guide");
            return;
        }
        if (menu.used) {
            return;
        }
        menu.used = true;
        var targetId = menu.slots.get(slot);
        // 화면을 닫은 다음 틱에 처리한다 (클릭 처리 중 순간이동·인벤토리 변경을 피한다)
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            staff.closeInventory();
            visit(staff, targetId);
        });
    }

    /** 확인 → 이동권 1장 차감 → 순간이동 → 전체 채팅 알림. 이동이 실패하면 차감한 이동권을 돌려준다. */
    void visit(Player staff, UUID targetId) {
        if (!settings.enabled() || !staff.isOnline()) {
            return;
        }
        if (!onDuty.test(staff)) {
            messages.send(staff, "cityhall.staff-only");
            return;
        }
        var target = plugin.getServer().getPlayer(targetId);
        if (target == null || requests.get(targetId).isEmpty()) {
            messages.send(staff, "cityhall.request-gone");
            return;
        }
        if (CustomItems.count(staff, settings.ticketItem()) < 1) {
            messages.send(staff, "cityhall.no-ticket");
            return;
        }
        CustomItems.take(staff, new HashMap<>(Map.of(settings.ticketItem(), 1))); // take는 맵을 고치므로 바꿀 수 없는 Map.of를 직접 넘기지 않는다
        if (!staff.teleport(target.getLocation())) {
            CustomItems.give(staff, CustomItems.create(settings.ticketItem(), 1));
            messages.send(staff, "cityhall.teleport-failed");
            return;
        }
        if (settings.removeOnVisit()) {
            requests.remove(targetId);
        }
        messages.send(staff, "cityhall.visited", "player", target.getName());
        messages.send(target, "cityhall.staff-arrived", "player", staff.getName());
        plugin.getServer().broadcast(messages.get("cityhall.visit-announce", "player", target.getName(), "staff", staff.getName()));
    }
}
