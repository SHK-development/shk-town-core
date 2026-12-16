package kr.shkworld.shktown.listener.workbench;

import kr.shkworld.shktown.config.workbench.WorkbenchLayout;
import kr.shkworld.shktown.core.license.ProfessionalGrade;
import kr.shkworld.shktown.core.workbench.Recipe;
import kr.shkworld.shktown.core.workbench.RecipeFilter;
import kr.shkworld.shktown.core.workbench.StopReason;
import kr.shkworld.shktown.core.workbench.WorkbenchStatus;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.workbench.WorkbenchEngine;
import kr.shkworld.shktown.service.workbench.WorkbenchSession;
import kr.shkworld.shktown.service.workbench.WorkbenchView;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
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
    // 공통 툴팁 팔레트 (UI tools/ui/palette.json). 바닐라 NamedTextColor 대신 쓴다.
    private static final TextColor BODY = TextColor.color(0xBFB39A);
    private static final TextColor MUTED = TextColor.color(0x8F8272);
    private static final TextColor OK = TextColor.color(0x74D792);
    private static final TextColor BAD = TextColor.color(0xE58790);
    private static final TextColor HINT = TextColor.color(0xD8C7A5);
    private static final TextColor EMPHASIS = TextColor.color(0xF3EBDC);
    private static final TextColor FAVORITE = TextColor.color(0xE08A3C);
    private static final TextColor SELECTED = TextColor.color(0x9DB57A);
    /** 레시피 아이콘 툴팁 배경 스타일. 리소스팩에 없으면 바닐라 기본 스타일로 보인다. */
    private static final org.bukkit.NamespacedKey TIP_RECIPE = org.bukkit.NamespacedKey.fromString("shktown:tip_recipe");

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

    /** 레시피 아이콘이 놓이는 곳. 순서 이동 안내와 즐겨찾기 모델은 순서가 의미 있는 곳에서만 쓴다. */
    private enum Row { QUICK, LIST, FAVORITES }

    private static final class Holder implements InventoryHolder {
        private Inventory inventory;
        private WorkbenchLayout layout = WorkbenchLayout.DEFAULT;
        private Screen screen = Screen.PRODUCTION;
        private int page;
        /** 전체 레시피 화면의 필터. 화면을 오가도, 선택·즐겨찾기가 바뀌어도 유지한다. */
        private RecipeFilter filter = RecipeFilter.ALL;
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
            contents[slots.quick().get(i)] = recipeIcon(layout, player, session, recipe, recipe == selected, Row.QUICK);
        }
        fill(contents, slots.openList(), button(layout, "open-list", text("전체 레시피", EMPHASIS),
                List.of(line(session.recipes().size() + "종", BODY))));
        if (selected != null) {
            int slot = 0;
            for (var entry : selected.inputs().entrySet()) {
                if (slot >= slots.inputs().size()) {
                    break;
                }
                int have = count(player, entry.getKey());
                var color = have >= entry.getValue() ? OK : BAD;
                var material = named(item(entry.getKey()), null, List.of(
                        line("필요 " + entry.getValue() + "개", color), line("보유 " + have + "개", color)));
                // 필요 수량은 바닐라 개수 표시를 쓴다 (최대 스택을 넘으면 그 한도까지만 보인다).
                material.setAmount(Math.max(1, Math.min(material.getMaxStackSize(), entry.getValue())));
                if (have < entry.getValue()) {
                    shortModel(material, layout, entry.getKey());
                }
                contents[slots.inputs().get(slot++)] = material;
            }
            var outputLore = new ArrayList<>(List.of(
                    line("이번 작업 " + (selected.rewardTable() ? "성공 " : "생산 ") + status.produced()
                            + (selected.rewardTable() ? "회" : "개"), BODY),
                    line("실패 " + status.failed() + "회", BODY)));
            if (!selected.rewardTable()) {
                outputLore.add(line("1회 " + selected.outputs().get(selected.iconItem()) + "개", BODY));
            }
            outputLore.addAll(chances(session, selected));
            // 잠긴 품목도 결과물 아이콘은 그대로 두고 조건만 덧붙인다.
            outputLore.addAll(requirements(session, selected));
            var output = named(item(selected.iconItem()), null, outputLore);
            output.setAmount(Math.max(1, Math.min(output.getMaxStackSize(), status.produced())));
            fill(contents, slots.output(), output);
            fill(contents, slots.progress(), button(layout, "progress",
                    Component.text(String.format("%.1f / %.1f초", status.elapsedSeconds(), status.cycleSeconds())),
                    List.of(selected.rewardTable()
                                    ? line("확률 보너스 +" + format(session.rewardBonus()) + "%p", BODY)
                                    : line("성공률 " + format(status.successRate()) + "%", BODY),
                            line(stateText(status), HINT))));
            boolean favorite = session.quick().favorite(selected.id());
            var star = button(layout, favorite ? "favorite-on" : "favorite-off",
                    text(favorite ? "즐겨찾기 해제" : "즐겨찾기 등록", FAVORITE),
                    List.of(line("대상: " + selected.name(), BODY),
                            line(favorite ? "지금 즐겨찾기예요." : "아직 즐겨찾기가 아니에요.", BODY)));
            fill(contents, slots.favorite(), star);
        }
        int filled = (int) Math.floor(status.progress() * slots.bar().size());
        for (int i = 0; i < slots.bar().size(); i++) {
            contents[slots.bar().get(i)] = button(layout, i < filled ? "bar-filled" : "bar-empty",
                    Component.text(" "), List.of());
        }
        fill(contents, slots.info(), button(layout, "info", Component.text(session.placed().station().name()), List.of(
                line(session.profession().name() + " " + session.grade().label(), BODY),
                line(stateText(status), HINT))));

        // 시작·중단이 같은 칸이면 상태에 맞는 버튼 하나를 보여 준다.
        boolean running = status.state().equals("running");
        var startLore = new ArrayList<Component>();
        if (selected != null) {
            startLore.addAll(requirements(session, selected));
        }
        // 잠겼거나 고르지 않았으면 시작 버튼을 비활성 아이콘으로 바꾼다 (서버는 시작 때 자격을 다시 확인한다).
        boolean startable = selected != null && session.unlocked(selected);
        var start = startable ? button(layout, "start", text("가공 시작", OK), startLore)
                : button(layout, "start-disabled", text("가공할 수 없어요", BAD),
                        selected == null ? List.of(line("레시피를 먼저 골라 주세요.", BODY)) : startLore);
        var stop = button(layout, "stop", text("가공 중단", BAD), List.of());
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
        var recipes = visible(holder, player, session);
        var selected = session.production().recipe().orElse(null);
        int pages = pages(holder, recipes.size());
        holder.page = Math.max(0, Math.min(holder.page, pages - 1));
        int first = holder.page * slots.recipes().size();
        for (int i = 0; i < slots.recipes().size() && first + i < recipes.size(); i++) {
            var recipe = recipes.get(first + i);
            contents[slots.recipes().get(i)] = recipeIcon(layout, player, session, recipe, recipe == selected,
                    holder.filter == RecipeFilter.FAVORITES ? Row.FAVORITES : Row.LIST);
        }
        if (recipes.isEmpty()) {
            fill(contents, slots.recipes().subList(0, 1), button(layout, "empty",
                    text(emptyText(holder.filter), BODY), List.of()));
        }
        var position = (holder.page + 1) + " / " + pages;
        fill(contents, slots.back(), button(layout, "back", Component.text("뒤로"), List.of()));
        fill(contents, slots.prev(), button(layout, "prev", Component.text("이전"),
                List.of(line(position, BODY))));
        fill(contents, slots.next(), button(layout, "next", Component.text("다음"),
                List.of(line(position, BODY))));
        fill(contents, slots.page(), button(layout, "page", Component.text(position), List.of()));
        filterButton(contents, holder, slots.filterAll(), RecipeFilter.ALL, "filter-all", "전체", "모든 레시피를 보여 줘요.");
        filterButton(contents, holder, slots.filterFavorites(), RecipeFilter.FAVORITES, "filter-favorites", "즐겨찾기",
                "즐겨찾기를 정한 순서대로 보여 줘요.");
        filterButton(contents, holder, slots.filterCraftable(), RecipeFilter.CRAFTABLE, "filter-craftable", "제작 가능",
                "자격과 재료를 모두 갖춘 레시피만 보여 줘요.");
    }

    private void filterButton(ItemStack[] contents, Holder holder, List<Integer> slots, RecipeFilter filter, String key,
                              String label, String description) {
        boolean active = holder.filter == filter;
        var lore = List.of(line(description, BODY),
                line(active ? "지금 보고 있어요" : "클릭해서 바꿔요", active ? OK : HINT));
        var stack = button(holder.layout, active ? key + "-active" : key, text(label, active ? OK : EMPHASIS), lore);
        if (active) {
            stack.editMeta(meta -> meta.setEnchantmentGlintOverride(true));
        }
        fill(contents, slots, stack);
    }

    private static String emptyText(RecipeFilter filter) {
        return switch (filter) {
            case FAVORITES -> "즐겨찾기한 레시피가 없어요";
            case CRAFTABLE -> "지금 만들 수 있는 레시피가 없어요";
            default -> "레시피가 없어요";
        };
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
            clickRecipes(player, holder, session, event.getRawSlot(), event.getClick());
        }
    }

    private static boolean shift(ClickType click) {
        return click == ClickType.SHIFT_LEFT || click == ClickType.SHIFT_RIGHT;
    }

    private void clickProduction(Player player, Holder holder, WorkbenchSession session, int slot, ClickType click) {
        var slots = holder.layout.production();
        int quick = slots.quick().indexOf(slot);
        if (quick >= 0) {
            if (quick >= holder.quick.size()) {
                return;
            }
            var id = holder.quick.get(quick).id();
            if (shift(click) && session.quick().favorite(id)) {
                int step = click == ClickType.SHIFT_LEFT ? -1 : 1;
                engine.moveFavorite(player, id, session.quick().favorites().indexOf(id) + step);
            } else if (click == ClickType.RIGHT) {
                engine.toggleFavorite(player, id);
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

    private void clickRecipes(Player player, Holder holder, WorkbenchSession session, int slot, ClickType click) {
        var slots = holder.layout.list();
        var recipes = visible(holder, player, session);
        int index = slots.recipes().indexOf(slot);
        if (slots.back().contains(slot)) {
            show(player, holder, session, Screen.PRODUCTION);
        } else if (slots.filterAll().contains(slot)) {
            filter(player, holder, session, RecipeFilter.ALL);
        } else if (slots.filterFavorites().contains(slot)) {
            filter(player, holder, session, RecipeFilter.FAVORITES);
        } else if (slots.filterCraftable().contains(slot)) {
            filter(player, holder, session, RecipeFilter.CRAFTABLE);
        } else if (slots.prev().contains(slot) && holder.page > 0) {
            holder.page--;
            update(player, session, engine.status(player.getUniqueId()));
        } else if (slots.next().contains(slot) && holder.page < pages(holder, recipes.size()) - 1) {
            holder.page++;
            update(player, session, engine.status(player.getUniqueId()));
        } else if (index >= 0 && holder.page * slots.recipes().size() + index < recipes.size()) {
            var recipe = recipes.get(holder.page * slots.recipes().size() + index);
            var favorites = session.quick().favorites();
            if (shift(click) && holder.filter == RecipeFilter.FAVORITES && favorites.contains(recipe.id())) {
                // 즐겨찾기 필터에서는 목록 순서가 곧 사용자 지정 순서다: Shift+좌클릭/우클릭으로 한 칸씩 옮긴다.
                int step = click == ClickType.SHIFT_LEFT ? -1 : 1;
                engine.moveFavorite(player, recipe.id(), favorites.indexOf(recipe.id()) + step);
            } else if (click == ClickType.RIGHT) {
                engine.toggleFavorite(player, recipe.id());
            } else {
                engine.select(player, recipe.id());
                // 선택됐으면(잠긴 품목 포함) 상세를 보이는 생산 화면으로 돌아간다. 생산 중 잠긴 품목은 목록에 남는다.
                if (session.production().recipe().filter(r -> r == recipe).isPresent()) {
                    show(player, holder, session, Screen.PRODUCTION);
                }
            }
        }
    }

    private void filter(Player player, Holder holder, WorkbenchSession session, RecipeFilter filter) {
        if (holder.filter != filter) {
            holder.filter = filter;
            holder.page = 0;
        }
        update(player, session, engine.status(player.getUniqueId()));
    }

    /** 현재 필터를 적용한 목록. 그릴 때와 클릭할 때 같은 값을 쓴다. */
    private List<Recipe> visible(Holder holder, Player player, WorkbenchSession session) {
        return holder.filter.apply(session.recipes(), session.quick().favorites(), session::unlocked,
                id -> count(player, id));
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
        // 작업대와 품목의 조건 가운데 더 높은 등급 (번호가 작을수록 높다).
        int rank = Math.min(session.placed().station().minRank(), recipe.unlockRank());
        if (rank != Recipe.ANY_RANK) {
            lines.add(line(ProfessionalGrade.ofNumber(rank).label() + "부터 가능", BAD));
        }
        return lines;
    }

    /** 성공률 한 줄, 또는 보상표(재활용)면 보상별 최종 확률(등급·작업대 보너스 포함, 100% 상한)과 판정 횟수. */
    private List<Component> chances(WorkbenchSession session, Recipe recipe) {
        if (!recipe.rewardTable()) {
            return List.of(line("성공률 " + format(session.successRate(recipe)) + "%", BODY));
        }
        var lines = new ArrayList<Component>();
        for (var reward : recipe.rewards()) {
            double chance = Math.max(0, Math.min(100, reward.chance() + session.rewardBonus()));
            lines.add(line("보상 " + displayName(reward.item()) + " " + format(chance) + "%"
                    + (reward.rolls() > 1 ? " × " + reward.rolls() + "회" : ""), BODY));
        }
        return lines;
    }

    private ItemStack recipeIcon(WorkbenchLayout layout, Player player, WorkbenchSession session, Recipe recipe,
                                 boolean selected, Row row) {
        boolean unlocked = session.unlocked(recipe);
        boolean favorite = session.quick().favorite(recipe.id());
        var lore = new ArrayList<Component>();
        recipe.inputs().forEach((id, n) -> lore.add(line("재료 " + displayName(id) + " ×" + n + " (보유 " + count(player, id) + ")",
                BODY)));
        recipe.outputs().forEach((id, n) -> lore.add(line("결과 " + displayName(id) + " ×" + n, BODY)));
        lore.addAll(chances(session, recipe));
        lore.add(line("제작 시간 " + format(recipe.seconds()) + "초", BODY));
        if (recipe.fee() > 0) {
            lore.add(line("이용료 " + recipe.fee() + "원", BODY));
        }
        lore.addAll(requirements(session, recipe));
        // 선택(초록 이름·반짝임)과 즐겨찾기(금색 ★)는 서로 독립이다.
        if (selected) {
            lore.add(line("선택됨", OK));
        }
        lore.add(line(favorite ? "★ 즐겨찾기" : "☆ 즐겨찾기 아님", favorite ? FAVORITE : MUTED));
        lore.add(line("좌클릭: " + (unlocked ? "선택" : "상세 보기"), HINT));
        lore.add(line("우클릭: 즐겨찾기 " + (favorite ? "해제" : "등록"), HINT));
        if (favorite && row != Row.LIST) {
            lore.add(line("Shift+좌클릭/우클릭: 순서 이동", MUTED));
        }
        var color = !unlocked ? MUTED : selected ? SELECTED : EMPHASIS;
        var title = Component.text((unlocked ? "" : "[잠김] ") + recipe.name(), color)
                .decoration(TextDecoration.ITALIC, false);
        if (favorite) {
            title = Component.text("★ ", FAVORITE).decoration(TextDecoration.ITALIC, false).append(title);
        }
        var icon = named(item(recipe.iconItem()), title, lore);
        icon.editMeta(meta -> meta.setTooltipStyle(TIP_RECIPE));
        if (selected) {
            icon.editMeta(meta -> meta.setEnchantmentGlintOverride(true));
        }
        if (!unlocked) {
            model(icon, layout.lockedModel(), recipe);
        } else if (row != Row.LIST && favorite) {
            model(icon, layout.favoriteModel(), recipe);
        }
        return icon;
    }

    /** 모자란 재료 칸에 부족 표시 모델을 건다. 모델이 없는 재료({@code short-items}에 없음)는 기존 아이콘을 유지한다. */
    private static void shortModel(ItemStack stack, WorkbenchLayout layout, String materialId) {
        if (layout.shortModel().isEmpty()
                || !layout.shortItems().isEmpty() && !layout.shortItems().contains(materialId)) {
            return;
        }
        var key = NamespacedKey.fromString(layout.shortModel().replace("{item}",
                materialId.substring(materialId.indexOf(':') + 1)));
        if (key != null) {
            stack.editMeta(meta -> meta.setItemModel(key));
        }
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
            // 명령(/작업대 상태)과 같은 workbench.state.* 문구. GUI는 공간이 있어 중단 사유를 붙인다 (UI/UX 2026-12-16).
            case "running" -> plain(messages.get("workbench.state.running"));
            case "stopped" -> plain(messages.get("workbench.state.stopped")) + ": "
                    + plain(messages.get("workbench.reason." + status.reason().replace('_', '-')));
            default -> plain(messages.get("workbench.state.idle"));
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

    private static Component text(String text, TextColor color) {
        return Component.text(text, color);
    }

    private static Component line(String text, TextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    private static String format(double value) {
        return value == Math.floor(value) ? String.valueOf((long) value) : String.format("%.1f", value);
    }
}
