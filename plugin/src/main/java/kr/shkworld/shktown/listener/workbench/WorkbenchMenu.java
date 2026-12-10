package kr.shkworld.shktown.listener.workbench;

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
 * <pre>
 * 0~8   레시피 (클릭: 선택)
 * 18~21 재료(보유량)   22 진행   24 결과(이번 작업 생산 수)
 * 27~35 진행 막대
 * 36 정보   39 시작   40 중단   44 닫기
 * </pre>
 */
public final class WorkbenchMenu implements WorkbenchView, Listener {
    private static final int[] INPUTS = {18, 19, 20, 21};
    private static final int ARROW = 22;
    private static final int OUTPUT = 24;
    private static final int BAR = 27;
    private static final int INFO = 36;
    private static final int START = 39;
    private static final int STOP = 40;
    private static final int CLOSE = 44;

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
        private boolean closing;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    @Override
    public void open(Player player, WorkbenchSession session) {
        var holder = new Holder();
        holder.inventory = player.getServer().createInventory(holder, 45,
                messages.get("workbench.menu.title", "station", session.placed().station().name()));
        holder.recipes = session.recipes();
        open.put(player.getUniqueId(), holder);
        player.openInventory(holder.inventory);
    }

    @Override
    public void update(Player player, WorkbenchSession session, WorkbenchStatus status) {
        var holder = open.get(player.getUniqueId());
        if (holder == null) {
            return;
        }
        var inv = holder.inventory;
        inv.clear();
        var selected = session.production().recipe().orElse(null);
        for (int i = 0; i < holder.recipes.size() && i < 9; i++) {
            var recipe = holder.recipes.get(i);
            inv.setItem(i, recipeIcon(player, session, recipe, recipe == selected));
        }
        if (selected != null) {
            int slot = 0;
            for (var entry : selected.inputs().entrySet()) {
                if (slot >= INPUTS.length) {
                    break;
                }
                int have = count(player, entry.getKey());
                inv.setItem(INPUTS[slot++], named(icon(entry.getKey()), null, List.of(
                        line("필요 " + entry.getValue() + "개 · 보유 " + have + "개",
                                have >= entry.getValue() ? NamedTextColor.GREEN : NamedTextColor.RED))));
            }
            var out = selected.outputs().entrySet().iterator().next();
            var output = named(icon(out.getKey()), null, List.of(
                    line("이번 작업 생산 " + status.produced() + "개 · 실패 " + status.failed() + "회", NamedTextColor.GRAY),
                    line("1회 " + out.getValue() + "개", NamedTextColor.GRAY)));
            output.setAmount(Math.max(1, Math.min(64, status.produced())));
            inv.setItem(OUTPUT, output);
            inv.setItem(ARROW, named(new ItemStack(Material.ARROW),
                    Component.text(String.format("%.1f / %.1f초", status.elapsedSeconds(), status.cycleSeconds())),
                    List.of(line("성공률 " + format(status.successRate()) + "%", NamedTextColor.GRAY),
                            line(stateText(status), NamedTextColor.YELLOW))));
        }
        int filled = (int) Math.floor(status.progress() * 9);
        for (int i = 0; i < 9; i++) {
            inv.setItem(BAR + i, named(new ItemStack(i < filled ? Material.LIME_STAINED_GLASS_PANE
                    : Material.GRAY_STAINED_GLASS_PANE), Component.text(" "), List.of()));
        }
        inv.setItem(INFO, named(new ItemStack(Material.BOOK), Component.text(session.placed().station().name()), List.of(
                line(session.profession().name() + " " + session.grade().label(), NamedTextColor.GRAY),
                line(stateText(status), NamedTextColor.YELLOW))));
        inv.setItem(START, named(new ItemStack(Material.LIME_CONCRETE), Component.text("가공 시작", NamedTextColor.GREEN),
                List.of()));
        inv.setItem(STOP, named(new ItemStack(Material.RED_CONCRETE), Component.text("가공 중단", NamedTextColor.RED),
                List.of()));
        inv.setItem(CLOSE, named(new ItemStack(Material.BARRIER), Component.text("닫기"), List.of()));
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
        if (slot < 9 && slot < holder.recipes.size()) {
            engine.select(player, holder.recipes.get(slot).id());
        } else if (slot == START) {
            engine.start(player);
        } else if (slot == STOP) {
            engine.stop(player);
        } else if (slot == CLOSE) {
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
        lore.add(line("성공률 " + format(session.successRate(recipe)) + "% · " + format(recipe.seconds()) + "초",
                NamedTextColor.GRAY));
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
