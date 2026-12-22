package kr.shkworld.shktown.command.settings;

import kr.shkworld.shktown.message.Messages;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 통합 개인 설정 메뉴 {@code /설정} (S14). 기능 모듈이 켜질 때 {@link Toggle}을 등록하면 메뉴에 한 칸이 생긴다 (값은
 * 기존 {@code player_settings}에 모듈이 저장한다). 메뉴 안의 모든 클릭·드래그는 막으며 아이템은 꺼낼 수 없다.
 * 표시는 저장이 성공한 뒤({@code done})에만 갱신한다.
 */
public final class SettingsMenu implements CommandExecutor, Listener {
    public static final int MAX_TOGGLES = 27;

    /** 켜짐/꺼짐 개인 설정 한 항목. 구현은 값 저장·캐시 반영을 책임진다. */
    public interface Toggle {
        String id();

        Component title();

        Component description();

        boolean enabled(Player player);

        /** 저장에 성공했을 때만 {@code done}을 부른다 (메인 스레드). 실패하면 부르지 않는다. */
        void set(Player player, boolean on, Runnable done);
    }

    private static final class Holder implements InventoryHolder {
        private Inventory inventory;
        private final List<Toggle> toggles;

        Holder(List<Toggle> toggles) {
            this.toggles = toggles;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final JavaPlugin plugin;
    private final Messages messages;
    private final List<Toggle> toggles = new CopyOnWriteArrayList<>();

    public SettingsMenu(JavaPlugin plugin, Messages messages) {
        this.plugin = plugin;
        this.messages = messages;
    }

    /** {@code /설정}(인자 없음)이 상자 메뉴 대신 여는 외부 화면(Glyphwork 등). null이면 상자 메뉴. 상자 메뉴는 {@code /설정 상자}로 항상 연다. */
    private volatile java.util.function.Consumer<Player> externalMenu;

    public void externalMenu(java.util.function.Consumer<Player> externalMenu) {
        this.externalMenu = externalMenu;
    }

    public void enable() {
        var command = Objects.requireNonNull(plugin.getCommand("설정"));
        command.setExecutor(this);
        command.setTabCompleter((sender, cmd, alias, args) -> complete(args));
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    /** {@code /설정 [상자 | <항목ID> <켜기|끄기>]}의 탭 완성. 첫 인자는 상자·항목 ID, 둘째 인자는 켜기·끄기. */
    private List<String> complete(String[] args) {
        List<String> candidates;
        if (args.length == 1) {
            candidates = new java.util.ArrayList<>(List.of("상자"));
            toggles.forEach(toggle -> candidates.add(toggle.id()));
        } else if (args.length == 2 && !args[0].equals("상자")) {
            candidates = List.of("켜기", "끄기");
        } else {
            return List.of();
        }
        var typed = args[args.length - 1].toLowerCase();
        return candidates.stream().filter(item -> item.toLowerCase().startsWith(typed)).toList();
    }

    /** 같은 ID가 이미 있으면 무시한다 (모듈 재시작 등으로 중복 등록돼도 칸이 늘지 않는다). */
    public void register(Toggle toggle) {
        if (toggles.size() >= MAX_TOGGLES || toggles.stream().anyMatch(t -> t.id().equals(toggle.id()))) {
            return;
        }
        toggles.add(toggle);
    }

    /** 고를 것이 없어진 항목을 뺀다. */
    public void unregister(String id) {
        toggles.removeIf(toggle -> toggle.id().equals(id));
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "common.player-only");
            return true;
        }
        if (args.length == 2) {
            return setByCommand(player, args[0], args[1]);
        }
        boolean chest = args.length == 1 && args[0].equals("상자");
        if (args.length != 0 && !chest) {
            return false;
        }
        if (toggles.isEmpty()) {
            messages.send(player, "settings.empty");
            return true;
        }
        var external = externalMenu;
        if (external != null && !chest) {
            external.accept(player);
            return true;
        }
        open(player);
        return true;
    }

    /** {@code /설정 <항목ID> <켜기|끄기>}: 메뉴를 열지 않고 바꾼다. 항목 ID는 토글 ID(예: ui.hud)이며 메뉴와 같은 저장 경로를 쓴다. */
    private boolean setByCommand(Player player, String id, String value) {
        boolean on;
        switch (value) {
            case "켜기", "켜짐", "on" -> on = true;
            case "끄기", "꺼짐", "off" -> on = false;
            default -> {
                return false;
            }
        }
        var toggle = toggles.stream().filter(t -> t.id().equals(id)).findFirst();
        if (toggle.isEmpty()) {
            messages.send(player, "settings.unknown", "id", id);
            return true;
        }
        toggle.get().set(player, on, () -> { });
        return true;
    }

    private void open(Player player) {
        var snapshot = List.copyOf(toggles);
        var holder = new Holder(snapshot);
        int rows = Math.max(1, (snapshot.size() + 8) / 9);
        holder.inventory = Bukkit.createInventory(holder, rows * 9, messages.get("settings.title"));
        render(player, holder);
        player.openInventory(holder.inventory);
    }

    private void render(Player player, Holder holder) {
        for (int slot = 0; slot < holder.toggles.size(); slot++) {
            var toggle = holder.toggles.get(slot);
            boolean on = toggle.enabled(player);
            var item = new ItemStack(on ? Material.LIME_DYE : Material.GRAY_DYE);
            var meta = item.getItemMeta();
            meta.displayName(toggle.title().decoration(TextDecoration.ITALIC, false));
            var lore = new ArrayList<Component>();
            lore.add(toggle.description().decoration(TextDecoration.ITALIC, false));
            lore.add(messages.get(on ? "settings.state-on" : "settings.state-off").decoration(TextDecoration.ITALIC, false));
            lore.add(messages.get("settings.click-hint").decoration(TextDecoration.ITALIC, false));
            meta.lore(lore);
            item.setItemMeta(meta);
            holder.inventory.setItem(slot, item);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Holder holder)) {
            return;
        }
        // 메뉴가 열려 있는 동안에는 위·아래 인벤토리 모든 클릭(시프트·숫자키·더블클릭 포함)을 막는다.
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)
                || event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= holder.toggles.size()) {
            return;
        }
        var toggle = holder.toggles.get(slot);
        toggle.set(player, !toggle.enabled(player), () -> {
            if (player.getOpenInventory().getTopInventory().getHolder() == holder) {
                render(player, holder);
            }
        });
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Holder) {
            event.setCancelled(true);
        }
    }

    /** 호퍼 등이 메뉴 인벤토리를 건드릴 일은 없지만 방어적으로 막는다. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onMove(InventoryMoveItemEvent event) {
        if (event.getSource().getHolder() instanceof Holder || event.getDestination().getHolder() instanceof Holder) {
            event.setCancelled(true);
        }
    }
}
