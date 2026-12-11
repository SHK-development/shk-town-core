package kr.shkworld.shktown.listener.workbench;

import kr.shkworld.shktown.config.workbench.WorkbenchLayout;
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
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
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
 * Core 작업대 화면 (Chest GUI). 한 인벤토리에서 <b>생산 화면</b>과 <b>전체 레시피 화면</b>을 바꿔 그린다: 화면을 바꿔도
 * 인벤토리를 닫지 않으므로 생산과 세션이 이어진다. 이 화면은 아이템을 보관하지 않는다: 모든 칸은 표시용이며
 * 클릭·드래그·Shift·숫자키·더블클릭을 모두 취소한다.
 *
 * <p>칸 배치·버튼 아이템·배경 글리프는 {@code workbench.yml}의 {@code gui.layouts.<직업>}에서 온다
 * ({@link WorkbenchLayout}). 기본 배치는 UI 시안을 옮긴 임시값이다.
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

    private enum Screen { PRODUCTION, RECIPES }

    private static final class Holder implements InventoryHolder {
        private Inventory inventory;
        private WorkbenchLayout layout = WorkbenchLayout.DEFAULT;
        private Screen screen = Screen.PRODUCTION;
        private int page;
        private String title = "";
        private boolean closing;
        /** 마지막으로 그린 빠른 접근 칸의 레시피 (칸 순서). 클릭은 보이는 것을 기준으로 처리한다. */
        private List<Recipe> quick = List.of();

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    @Override
    public void open(Player player, WorkbenchSession session) {
        var holder = new Holder();
        holder.layout = engine.config().layout(session.placed().station().profession());
        var title = title(holder, session);
        holder.title = legacy(title);
        holder.inventory = player.getServer().createInventory(holder, holder.layout.size(), title);
        open.put(player.getUniqueId(), holder);
        player.openInventory(holder.inventory);
    }

    /** 배경 글리프가 있으면 흰색 글리프 뒤에 이름을 붙인다 (글리프는 CraftEngine이 전송 패킷에서 바꾼다). */
    private Component title(Holder holder, WorkbenchSession session) {
        boolean production = holder.screen == Screen.PRODUCTION;
        String glyph = production ? holder.layout.production().titleGlyph() : holder.layout.list().titleGlyph();
        var name = production
                ? messages.get("workbench.menu.title", "station", session.placed().station().name())
                : messages.get("workbench.menu.list-title", "station", session.placed().station().name());
        if (glyph.isEmpty()) {
            return name;
        }
        return Component.text(glyph, NamedTextColor.WHITE)
                .append(Component.text(plain(name), NamedTextColor.DARK_GRAY));
    }

    @Override
    public void update(Player player, WorkbenchSession session, WorkbenchStatus status) {
        var holder = open.get(player.getUniqueId());
        if (holder == null) {
            return;
        }
        var contents = new ItemStack[holder.layout.size()];
        if (holder.screen == Screen.PRODUCTION) {
            drawProduction(contents, holder, player, session, status);
        } else {
            drawRecipes(contents, holder, player, session);
        }
        holder.inventory.setContents(contents);
    }

    /** 같은 인벤토리의 내용과 제목만 바꾼다 (닫기·다시 열기가 없어 InventoryCloseEvent가 나지 않는다). */
    @SuppressWarnings("deprecation") // 열린 화면의 제목을 바꾸는 Paper API는 문자열을 받는 이 메서드뿐이다.
    private void show(Player player, Holder holder, WorkbenchSession session, Screen screen) {
        holder.screen = screen;
        var title = legacy(title(holder, session));
        var view = player.getOpenInventory();
        if (!title.equals(holder.title) && view.getTopInventory().getHolder() == holder) {
            view.setTitle(title);
            holder.title = title;
        }
        update(player, session, engine.status(player.getUniqueId()));
    }

    private void drawProduction(ItemStack[] contents, Holder holder, Player player, WorkbenchSession session,
                                WorkbenchStatus status) {
        var layout = holder.layout;
        var slots = layout.production();
        var selected = session.production().recipe().orElse(null);
        holder.quick = session.quickRecipes(slots.quick().size());
        for (int i = 0; i < holder.quick.size(); i++) {
            var recipe = holder.quick.get(i);
            contents[slots.quick().get(i)] = recipeIcon(layout, player, session, recipe, recipe == selected, true);
        }
        fill(contents, slots.openList(), button(layout, "open-list", text("전체 레시피", NamedTextColor.AQUA),
                List.of(line(session.recipes().size() + "종", NamedTextColor.GRAY))));
        if (selected != null) {
            int slot = 0;
            for (var entry : selected.inputs().entrySet()) {
                if (slot >= slots.inputs().size()) {
                    break;
                }
                int have = count(player, entry.getKey());
                var color = have >= entry.getValue() ? NamedTextColor.GREEN : NamedTextColor.RED;
                contents[slots.inputs().get(slot++)] = named(item(entry.getKey()), null, List.of(
                        line("필요 " + entry.getValue() + "개", color), line("보유 " + have + "개", color)));
            }
            var out = selected.outputs().entrySet().iterator().next();
            var output = named(item(out.getKey()), null, List.of(
                    line("이번 작업 생산 " + status.produced() + "개", NamedTextColor.GRAY),
                    line("실패 " + status.failed() + "회", NamedTextColor.GRAY),
                    line("1회 " + out.getValue() + "개", NamedTextColor.GRAY),
                    line("성공률 " + format(status.successRate()) + "%", NamedTextColor.GRAY)));
            output.setAmount(Math.max(1, Math.min(output.getMaxStackSize(), status.produced())));
            fill(contents, slots.output(), output);
            fill(contents, slots.progress(), button(layout, "progress",
                    Component.text(String.format("%.1f / %.1f초", status.elapsedSeconds(), status.cycleSeconds())),
                    List.of(line("성공률 " + format(status.successRate()) + "%", NamedTextColor.GRAY),
                            line(stateText(status), NamedTextColor.YELLOW))));
            boolean favorite = session.quick().favorite(selected.id());
            var star = button(layout, favorite ? "favorite-on" : "favorite-off",
                    text(favorite ? "즐겨찾기 해제" : "즐겨찾기 등록", NamedTextColor.GOLD),
                    List.of(line(selected.name(), NamedTextColor.GRAY)));
            fill(contents, slots.favorite(), star);
        }
        int filled = (int) Math.floor(status.progress() * slots.bar().size());
        for (int i = 0; i < slots.bar().size(); i++) {
            contents[slots.bar().get(i)] = button(layout, i < filled ? "bar-filled" : "bar-empty",
                    Component.text(" "), List.of());
        }
        fill(contents, slots.info(), button(layout, "info", Component.text(session.placed().station().name()), List.of(
                line(session.profession().name() + (session.grade() == null ? " (라이센스 없음)"
                        : " " + session.grade().label()), NamedTextColor.GRAY),
                line(stateText(status), NamedTextColor.YELLOW))));

        // 시작·중단이 같은 칸이면 상태에 맞는 버튼 하나를 보여 준다.
        boolean running = status.state().equals("running");
        var startLore = new ArrayList<Component>();
        if (selected != null) {
            startLore.addAll(requirements(session, selected));
        }
        var start = button(layout, "start", text("가공 시작", NamedTextColor.GREEN), startLore);
        var stop = button(layout, "stop", text("가공 중단", NamedTextColor.RED), List.of());
        for (int slot : slots.start()) {
            contents[slot] = running && slots.stop().contains(slot) ? stop.clone() : start.clone();
        }
        for (int slot : slots.stop()) {
            if (!slots.start().contains(slot)) {
                contents[slot] = stop.clone();
            }
        }
        fill(contents, slots.close(), button(layout, "close", Component.text("닫기"), List.of()));
    }

    private void drawRecipes(ItemStack[] contents, Holder holder, Player player, WorkbenchSession session) {
        var layout = holder.layout;
        var slots = layout.list();
        var recipes = session.recipes();
        var selected = session.production().recipe().orElse(null);
        int pages = pages(holder, recipes.size());
        holder.page = Math.max(0, Math.min(holder.page, pages - 1));
        int first = holder.page * slots.recipes().size();
        for (int i = 0; i < slots.recipes().size() && first + i < recipes.size(); i++) {
            var recipe = recipes.get(first + i);
            contents[slots.recipes().get(i)] = recipeIcon(layout, player, session, recipe, recipe == selected, false);
        }
        var position = (holder.page + 1) + " / " + pages;
        fill(contents, slots.back(), button(layout, "back", Component.text("뒤로"), List.of()));
        fill(contents, slots.prev(), button(layout, "prev", Component.text("이전"),
                List.of(line(position, NamedTextColor.GRAY))));
        fill(contents, slots.next(), button(layout, "next", Component.text("다음"),
                List.of(line(position, NamedTextColor.GRAY))));
        fill(contents, slots.page(), button(layout, "page", Component.text(position), List.of()));
    }

    private static int pages(Holder holder, int count) {
        int perPage = holder.layout.list().recipes().size();
        return Math.max(1, (count + perPage - 1) / perPage);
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
        var session = engine.session(player.getUniqueId()).orElse(null);
        if (session == null) {
            return;
        }
        if (holder.screen == Screen.PRODUCTION) {
            clickProduction(player, holder, session, event.getRawSlot(), event.getClick());
        } else {
            clickRecipes(player, holder, session, event.getRawSlot());
        }
    }

    private void clickProduction(Player player, Holder holder, WorkbenchSession session, int slot, ClickType click) {
        var slots = holder.layout.production();
        int quick = slots.quick().indexOf(slot);
        if (quick >= 0) {
            if (quick >= holder.quick.size()) {
                return;
            }
            var id = holder.quick.get(quick).id();
            boolean shift = click == ClickType.SHIFT_LEFT || click == ClickType.SHIFT_RIGHT;
            if (shift && session.quick().favorite(id)) {
                int step = click == ClickType.SHIFT_LEFT ? -1 : 1;
                engine.moveFavorite(player, id, session.quick().favorites().indexOf(id) + step);
            } else {
                engine.select(player, id);
            }
        } else if (slots.openList().contains(slot)) {
            holder.page = 0;
            show(player, holder, session, Screen.RECIPES);
        } else if (slots.favorite().contains(slot)) {
            session.production().recipe().ifPresent(r -> engine.toggleFavorite(player, r.id()));
        } else if (slots.start().contains(slot) || slots.stop().contains(slot)) {
            boolean start = slots.start().contains(slot);
            if (start && slots.stop().contains(slot)) {
                start = !engine.status(player.getUniqueId()).state().equals("running");
            }
            if (start) {
                engine.start(player);
            } else {
                engine.stop(player);
            }
        } else if (slots.close().contains(slot)) {
            player.closeInventory();
        }
    }

    private void clickRecipes(Player player, Holder holder, WorkbenchSession session, int slot) {
        var slots = holder.layout.list();
        var recipes = session.recipes();
        int index = slots.recipes().indexOf(slot);
        if (slots.back().contains(slot)) {
            show(player, holder, session, Screen.PRODUCTION);
        } else if (slots.prev().contains(slot) && holder.page > 0) {
            holder.page--;
            update(player, session, engine.status(player.getUniqueId()));
        } else if (slots.next().contains(slot) && holder.page < pages(holder, recipes.size()) - 1) {
            holder.page++;
            update(player, session, engine.status(player.getUniqueId()));
        } else if (index >= 0 && holder.page * slots.recipes().size() + index < recipes.size()) {
            var recipe = recipes.get(holder.page * slots.recipes().size() + index);
            engine.select(player, recipe.id());
            // 선택됐으면(잠긴 품목 포함) 상세를 보이는 생산 화면으로 돌아간다. 생산 중 잠긴 품목은 목록에 남는다.
            if (session.production().recipe().filter(r -> r == recipe).isPresent()) {
                show(player, holder, session, Screen.PRODUCTION);
            }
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

    /** 잠긴 이유 (생산할 수 있으면 빈 목록). */
    private List<Component> requirements(WorkbenchSession session, Recipe recipe) {
        if (session.unlocked(recipe)) {
            return List.of();
        }
        var lines = new ArrayList<Component>();
        if (session.grade() == null) {
            lines.add(line(session.profession().name() + " 라이센스 필요", NamedTextColor.RED));
        }
        // 작업대와 품목의 조건 가운데 더 높은 등급 (번호가 작을수록 높다).
        int rank = Math.min(session.placed().station().minRank(), recipe.unlockRank());
        if (rank != Recipe.ANY_RANK) {
            lines.add(line(ProfessionalGrade.ofNumber(rank).label() + "부터 가능", NamedTextColor.RED));
        }
        return lines;
    }

    private ItemStack recipeIcon(WorkbenchLayout layout, Player player, WorkbenchSession session, Recipe recipe,
                                 boolean selected, boolean quickRow) {
        boolean unlocked = session.unlocked(recipe);
        boolean favorite = session.quick().favorite(recipe.id());
        var lore = new ArrayList<Component>();
        recipe.inputs().forEach((id, n) -> lore.add(line("재료 " + displayName(id) + " ×" + n + " (보유 " + count(player, id) + ")",
                NamedTextColor.GRAY)));
        recipe.outputs().forEach((id, n) -> lore.add(line("결과 " + displayName(id) + " ×" + n, NamedTextColor.GRAY)));
        lore.add(line("성공률 " + format(session.successRate(recipe)) + "%", NamedTextColor.GRAY));
        lore.add(line("제작 시간 " + format(recipe.seconds()) + "초", NamedTextColor.GRAY));
        if (recipe.fee() > 0) {
            lore.add(line("이용료 " + recipe.fee() + "원", NamedTextColor.GRAY));
        }
        if (favorite) {
            lore.add(line("★ 즐겨찾기", NamedTextColor.GOLD));
            if (quickRow) {
                lore.add(line("Shift+좌·우클릭: 순서 이동", NamedTextColor.DARK_GRAY));
            }
        }
        lore.addAll(requirements(session, recipe));
        if (selected) {
            lore.add(line("선택됨", NamedTextColor.GREEN));
        } else {
            lore.add(line(unlocked ? "클릭하여 선택" : "클릭하여 상세 보기", NamedTextColor.YELLOW));
        }
        var color = !unlocked ? NamedTextColor.DARK_GRAY : selected ? NamedTextColor.GREEN : NamedTextColor.WHITE;
        var icon = named(item(recipe.outputs().keySet().iterator().next()),
                text(unlocked ? recipe.name() : "[잠김] " + recipe.name(), color), lore);
        if (selected) {
            icon.editMeta(meta -> meta.setEnchantmentGlintOverride(true));
        }
        if (!unlocked) {
            model(icon, layout.lockedModel(), recipe);
        } else if (quickRow && favorite) {
            model(icon, layout.favoriteModel(), recipe);
        }
        return icon;
    }

    private static void model(ItemStack stack, String template, Recipe recipe) {
        if (template.isEmpty()) {
            return;
        }
        var key = NamespacedKey.fromString(template.replace("{recipe}", recipe.id()));
        if (key != null) {
            stack.editMeta(meta -> meta.setItemModel(key));
        }
    }

    private ItemStack button(WorkbenchLayout layout, String key, Component name, List<Component> lore) {
        var icon = layout.icons().get(key);
        var stack = named(item(icon.item()), name, lore);
        var model = icon.model().isEmpty() ? null : NamespacedKey.fromString(icon.model());
        if (model != null) {
            stack.editMeta(meta -> meta.setItemModel(model));
        }
        return stack;
    }

    private static void fill(ItemStack[] contents, List<Integer> slots, ItemStack stack) {
        for (int slot : slots) {
            contents[slot] = stack.clone();
        }
    }

    private String stateText(WorkbenchStatus status) {
        return switch (status.state()) {
            case "running" -> "가공 중";
            case "stopped" -> "중단됨: " + plain(messages.get("workbench.reason." + status.reason().replace('_', '-')));
            default -> "대기 중";
        };
    }

    private static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    private static String legacy(Component component) {
        return LegacyComponentSerializer.legacySection().serialize(component);
    }

    /** 바닐라 재질 이름 또는 CraftEngine ID로 아이템을 만든다. 없으면 이름을 붙인 종이. */
    private ItemStack item(String id) {
        var cached = icons.computeIfAbsent(id, key -> {
            var material = Material.matchMaterial(key);
            if (material != null && material.isItem() && !material.isAir()) {
                return new ItemStack(material);
            }
            try {
                return CustomItems.create(key, 1);
            } catch (RuntimeException e) {
                return named(new ItemStack(Material.PAPER), Component.text(key), List.of());
            }
        });
        return cached.clone();
    }

    private String displayName(String id) {
        return plain(item(id).effectiveName());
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

    private static Component text(String text, NamedTextColor color) {
        return Component.text(text, color);
    }

    private static Component line(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    private static String format(double value) {
        return value == Math.floor(value) ? String.valueOf((long) value) : String.format("%.1f", value);
    }
}
