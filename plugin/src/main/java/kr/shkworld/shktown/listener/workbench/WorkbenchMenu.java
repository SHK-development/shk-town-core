package kr.shkworld.shktown.listener.workbench;

import kr.shkworld.shktown.config.workbench.WorkbenchConfig;
import kr.shkworld.shktown.core.license.ProfessionalGrade;
import kr.shkworld.shktown.core.workbench.Recipe;
import kr.shkworld.shktown.core.workbench.StopReason;
import kr.shkworld.shktown.core.workbench.WorkbenchStatus;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.workbench.WorkbenchEngine;
import kr.shkworld.shktown.service.workbench.WorkbenchSession;
import kr.shkworld.shktown.service.workbench.WorkbenchView;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 작업대 <b>임시</b> GUI (기능 검증용, S16). 최종 화면은 UI 세션이 Glyphwork·커스텀 인벤토리를 비교해 정한다.
 * 이 화면은 아이템을 보관하지 않는다: 모든 칸은 표시용이며 클릭·드래그·Shift·숫자키·더블클릭을 모두 취소한다.
 *
 * 칸 배치는 {@code workbench.yml}의 {@code gui.layouts.<직업>}에서 온다 ({@link WorkbenchConfig.Layout}).
 * 설정이 없으면 기본 배치: 0~8 레시피, 18~21 재료, 22 진행, 24 결과, 27~35 진행 막대, 36 정보, 39 시작, 40 중단, 44 닫기.
 */
public final class WorkbenchMenu implements WorkbenchView, Listener {
    private final Messages messages;
    private WorkbenchEngine engine;
    private final Map<UUID, Holder> open = new HashMap<>();
    private final Map<String, ItemStack> icons = new HashMap<>();

    public WorkbenchMenu(Messages messages) {
        this.messages = messages;
    }

    public void bind(WorkbenchEngine engine) {
        this.engine = engine;
    }

    private static final class Holder implements InventoryHolder {
        private Inventory inventory;
        private List<Recipe> recipes = List.of();
        private WorkbenchConfig.Layout layout = WorkbenchConfig.Layout.DEFAULT;
        private boolean closing;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    @Override
    public void open(Player player, WorkbenchSession session) {
        var holder = new Holder();
        holder.layout = engine.config().layout(session.placed().station().profession());
        holder.inventory = player.getServer().createInventory(holder, WorkbenchConfig.Layout.SIZE,
                title(holder.layout, session.placed().station().name()));
        holder.recipes = session.recipes();
        open.put(player.getUniqueId(), holder);
        player.openInventory(holder.inventory);
    }

    /** 배경 글리프가 있으면 흰색 글리프 뒤에 이름을 붙인다 (글리프는 CraftEngine이 전송 패킷에서 바꾼다). */
    private Component title(WorkbenchConfig.Layout layout, String station) {
        if (layout.titleGlyph().isEmpty()) {
            return messages.get("workbench.menu.title", "station", station);
        }
        return Component.text(layout.titleGlyph(), NamedTextColor.WHITE)
                .append(Component.text(station, NamedTextColor.DARK_GRAY));
    }

    @Override
    public void update(Player player, WorkbenchSession session, WorkbenchStatus status) {
        var holder = open.get(player.getUniqueId());
        if (holder == null) {
            return;
        }
        var inv = holder.inventory;
        var layout = holder.layout;
        inv.clear();
        var selected = session.production().recipe().orElse(null);
        for (int i = 0; i < holder.recipes.size() && i < layout.recipes().size(); i++) {
            var recipe = holder.recipes.get(i);
            inv.setItem(layout.recipes().get(i), recipeIcon(player, session, recipe, recipe == selected));
        }
        if (selected != null) {
            int slot = 0;
            for (var entry : selected.inputs().entrySet()) {
                if (slot >= layout.inputs().size()) {
                    break;
                }
                int have = count(player, entry.getKey());
                var color = have >= entry.getValue() ? NamedTextColor.GREEN : NamedTextColor.RED;
                inv.setItem(layout.inputs().get(slot++), named(icon(entry.getKey()), null, List.of(
                        line("필요 " + entry.getValue() + "개", color), line("보유 " + have + "개", color))));
            }
            var out = selected.outputs().entrySet().iterator().next();
            var output = named(icon(out.getKey()), null, List.of(
                    line("이번 작업 생산 " + status.produced() + "개", NamedTextColor.GRAY),
                    line("실패 " + status.failed() + "회", NamedTextColor.GRAY),
                    line("1회 " + out.getValue() + "개", NamedTextColor.GRAY)));
            output.setAmount(Math.max(1, Math.min(64, status.produced())));
            inv.setItem(layout.output(), output);
            inv.setItem(layout.progress(), named(new ItemStack(Material.ARROW),
                    Component.text(String.format("%.1f / %.1f초", status.elapsedSeconds(), status.cycleSeconds())),
                    List.of(line("성공률 " + format(status.successRate()) + "%", NamedTextColor.GRAY),
                            line(stateText(status), NamedTextColor.YELLOW))));
        }
        int filled = (int) Math.floor(status.progress() * 9);
        for (int i = 0; i < 9; i++) {
            inv.setItem(layout.bar() + i, named(new ItemStack(i < filled ? Material.LIME_STAINED_GLASS_PANE
                    : Material.GRAY_STAINED_GLASS_PANE), Component.text(" "), List.of()));
        }
        inv.setItem(layout.info(), named(new ItemStack(Material.BOOK), Component.text(session.placed().station().name()), List.of(
                line(session.profession().name() + " " + session.grade().label(), NamedTextColor.GRAY),
                line(stateText(status), NamedTextColor.YELLOW))));
        inv.setItem(layout.start(), named(new ItemStack(Material.LIME_CONCRETE), Component.text("가공 시작", NamedTextColor.GREEN),
                List.of()));
        inv.setItem(layout.stop(), named(new ItemStack(Material.RED_CONCRETE), Component.text("가공 중단", NamedTextColor.RED),
                List.of()));
        inv.setItem(layout.close(), named(new ItemStack(Material.BARRIER), Component.text("닫기"), List.of()));
    }

    @Override
    public void close(Player player, StopReason reason) {
        var holder = open.remove(player.getUniqueId());
        if (holder != null && player.getOpenInventory().getTopInventory().getHolder() == holder) {
            holder.closing = true;
            player.closeInventory();
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Holder holder)) {
            return;
        }
        // 위·아래 인벤토리 모두 막는다 (Shift 클릭·숫자키·더블클릭 수집으로 표시 아이템이 옮겨지지 않게).
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || event.getClickedInventory() != holder.inventory) {
            return;
        }
        int slot = event.getRawSlot();
        var layout = holder.layout;
        int recipe = layout.recipes().indexOf(slot);
        if (recipe >= 0 && recipe < holder.recipes.size()) {
            engine.select(player, holder.recipes.get(recipe).id());
        } else if (slot == layout.start()) {
            engine.start(player);
        } else if (slot == layout.stop()) {
            engine.stop(player);
        } else if (slot == layout.close()) {
            player.closeInventory();
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Holder) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getInventory().getHolder() instanceof Holder holder) || holder.closing) {
            return;
        }
        var id = event.getPlayer().getUniqueId();
        if (open.get(id) == holder) {
            open.remove(id);
            engine.close(id, StopReason.CLOSED, false);
        }
    }

    private ItemStack recipeIcon(Player player, WorkbenchSession session, Recipe recipe, boolean selected) {
        var lore = new ArrayList<Component>();
        recipe.inputs().forEach((id, n) -> lore.add(line("재료 " + displayName(id) + " ×" + n + " (보유 " + count(player, id) + ")",
                NamedTextColor.GRAY)));
        recipe.outputs().forEach((id, n) -> lore.add(line("결과 " + displayName(id) + " ×" + n, NamedTextColor.GRAY)));
        lore.add(line("성공률 " + format(session.successRate(recipe)) + "%", NamedTextColor.GRAY));
        lore.add(line("제작 시간 " + format(recipe.seconds()) + "초", NamedTextColor.GRAY));
        if (recipe.fee() > 0) {
            lore.add(line("이용료 " + recipe.fee() + "원", NamedTextColor.GRAY));
        }
        if (!session.unlocked(recipe)) {
            lore.add(line(ProfessionalGrade.ofNumber(recipe.unlockRank()).label() + "부터 가능", NamedTextColor.RED));
        } else if (selected) {
            lore.add(line("선택됨", NamedTextColor.GREEN));
        } else {
            lore.add(line("클릭하여 선택", NamedTextColor.YELLOW));
        }
        var icon = named(icon(recipe.outputs().keySet().iterator().next()),
                Component.text(recipe.name(), selected ? NamedTextColor.GREEN : NamedTextColor.WHITE), lore);
        if (selected) {
            icon.editMeta(meta -> meta.setEnchantmentGlintOverride(true));
        }
        return icon;
    }

    private String stateText(WorkbenchStatus status) {
        return switch (status.state()) {
            case "running" -> "가공 중";
            case "stopped" -> "중단됨: " + plain(messages.get("workbench.reason." + status.reason().replace('_', '-')));
            default -> "대기 중";
        };
    }

    private static String plain(Component component) {
        return net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(component);
    }

    private ItemStack icon(String id) {
        var cached = icons.computeIfAbsent(id, key -> {
            try {
                return CustomItems.create(key, 1);
            } catch (RuntimeException e) {
                return named(new ItemStack(Material.PAPER), Component.text(key), List.of());
            }
        });
        return cached.clone();
    }

    private String displayName(String id) {
        return plain(icon(id).effectiveName());
    }

    private static int count(Player player, String id) {
        int total = 0;
        for (var stack : player.getInventory().getStorageContents()) {
            if (id.equals(CustomItems.id(stack))) {
                total += stack.getAmount();
            }
        }
        return total;
    }

    private static ItemStack named(ItemStack stack, Component name, List<Component> lore) {
        stack.editMeta(meta -> {
            if (name != null) {
                meta.displayName(name.decoration(TextDecoration.ITALIC, false));
            }
            meta.lore(lore);
        });
        return stack;
    }

    private static Component line(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    private static String format(double value) {
        return value == Math.floor(value) ? String.valueOf((long) value) : String.format("%.1f", value);
    }
}
