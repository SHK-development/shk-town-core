package kr.shkworld.shktown.listener.workbench;

import kr.shkworld.shktown.config.workbench.WorkbenchLayout;
import kr.shkworld.shktown.core.common.TextWidth;
import kr.shkworld.shktown.core.license.ProfessionalGrade;
import kr.shkworld.shktown.core.workbench.CraftRoll;
import kr.shkworld.shktown.core.workbench.Recipe;
import kr.shkworld.shktown.core.workbench.RecipeFilter;
import kr.shkworld.shktown.core.workbench.StopReason;
import kr.shkworld.shktown.core.workbench.WorkbenchStatus;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.LoreTable;
import kr.shkworld.shktown.message.LoreTable.Line;
import kr.shkworld.shktown.listener.MenuNotice;
import kr.shkworld.shktown.listener.NoticeTitle;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.workbench.BlueprintItems;
import kr.shkworld.shktown.service.workbench.RecipeList;
import kr.shkworld.shktown.service.workbench.ResultText;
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
public final class WorkbenchMenu implements WorkbenchView, RecipeList, Listener {
    // 공통 툴팁 팔레트 (UI tools/ui/palette.json). 바닐라 NamedTextColor 대신 쓴다.
    private static final TextColor BODY = TextColor.color(0xBFB39A);
    private static final TextColor MUTED = TextColor.color(0x8F8272);
    private static final TextColor OK = TextColor.color(0x74D792);
    private static final TextColor BAD = TextColor.color(0xE58790);
    private static final TextColor EMPHASIS = TextColor.color(0xF3EBDC);
    private static final TextColor FAVORITE = TextColor.color(0xE08A3C);
    private static final TextColor SELECTED = TextColor.color(0x9DB57A);
    /** 레시피 아이콘 툴팁 배경 스타일. 리소스팩에 없으면 바닐라 기본 스타일로 보인다. */
    private static final org.bukkit.NamespacedKey TIP_RECIPE = org.bukkit.NamespacedKey.fromString("shktown:tip_recipe");

    private final Messages messages;
    private final ResultText results;
    private WorkbenchEngine engine;
    private final Map<UUID, Holder> open = new HashMap<>();
    private final Map<String, ItemStack> icons = new HashMap<>();

    public WorkbenchMenu(Messages messages) {
        this.results = new ResultText(messages);
        this.messages = messages;
    }

    public void bind(WorkbenchEngine engine) {
        this.engine = engine;
    }

    private enum Screen { PRODUCTION, RECIPES }

    /** 레시피 아이콘이 놓이는 곳. 즐겨찾기 모델은 순서가 의미 있는 곳에서만 쓴다. */
    private enum Row { QUICK, LIST, FAVORITES }

    private final class Holder implements InventoryHolder, NoticeTitle {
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
        /** 조리대에서 연 목록이면 고른 레시피를 받을 곳. 이 작업대의 생산 화면이면 null. */
        private RecipeList.Picker picker;
        /** 글 자리에 보일 안내. 없으면 null. */
        private String notice;

        @Override
        public Inventory getInventory() {
            return inventory;
        }

        @Override
        public boolean notice(Player player, String text) {
            notice = text;
            var session = engine.session(player.getUniqueId()).orElse(null);
            if (session == null || open.get(player.getUniqueId()) != this) {
                return false;
            }
            retitle(player, this, session);
            return session.result().isEmpty();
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
        boolean notice = session.result().isEmpty() && holder.notice != null;
        var name = session.result().isPresent() ? results.title(session, session.result().get())
                : notice ? Component.text(holder.notice, MenuNotice.TEXT_COLOR)
                : production ? messages.get("workbench.menu.title", "station", session.placed().station().name())
                : messages.get("workbench.menu.list-title", "station", session.placed().station().name());
        if (glyph.isEmpty()) {
            return name;
        }
        return Component.text(glyph, NamedTextColor.WHITE)
                .append(Component.text(plain(name), notice ? MenuNotice.TEXT_COLOR : NamedTextColor.DARK_GRAY));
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
        retitle(player, holder, session);
    }

    @Override
    public boolean openList(Player player, WorkbenchSession session, Picker picker) {
        var holder = new Holder();
        holder.picker = picker;
        holder.screen = Screen.RECIPES;
        holder.layout = engine.config().layout(session.placed().station().profession());
        var title = title(holder, session);
        holder.title = legacy(title);
        holder.inventory = player.getServer().createInventory(holder, holder.layout.size(), title);
        open.put(player.getUniqueId(), holder);
        if (player.openInventory(holder.inventory) == null) {
            open.remove(player.getUniqueId(), holder);
            return false;
        }
        update(player, session, engine.status(player.getUniqueId()));
        return true;
    }

    @Override
    public boolean showingList(UUID playerId) {
        var holder = open.get(playerId);
        return holder != null && holder.picker != null;
    }

    @Override
    public void leaveList(Player player) {
        var holder = open.remove(player.getUniqueId());
        if (holder != null) {
            holder.closing = true;
        }
    }

    /** 같은 인벤토리의 내용과 제목만 바꾼다 (닫기·다시 열기가 없어 InventoryCloseEvent가 나지 않는다). */
    private void show(Player player, Holder holder, WorkbenchSession session, Screen screen) {
        holder.screen = screen;
        update(player, session, engine.status(player.getUniqueId()));
    }

    /** 화면이나 방금 끝난 결과에 맞는 제목으로 바꾼다. */
    @SuppressWarnings("deprecation") // 열린 화면의 제목을 바꾸는 Paper API는 문자열을 받는 이 메서드뿐이다.
    private void retitle(Player player, Holder holder, WorkbenchSession session) {
        var title = legacy(title(holder, session));
        var view = player.getOpenInventory();
        if (!title.equals(holder.title) && view.getTopInventory().getHolder() == holder) {
            view.setTitle(title);
            holder.title = title;
        }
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
        fillButton(contents, layout, slots.openList(), button(layout, "open-list", name("workbench.menu.open-list", EMPHASIS), List.of()));
        if (selected != null) {
            int slot = 0;
            // 제작의 망치도 재료 칸에 함께 보인다 (1개 소모).
            var needs = new java.util.LinkedHashMap<>(selected.inputs());
            selected.hammer().ifPresent(hammer -> needs.merge(hammer.item(), 1, Integer::sum));
            for (var entry : needs.entrySet()) {
                if (slot >= slots.inputs().size()) {
                    break;
                }
                int have = count(player, entry.getKey());
                var material = named(item(entry.getKey()), name("workbench.menu.input", have >= entry.getValue() ? OK : BAD,
                        "item", displayName(entry.getKey()), "have", have, "count", entry.getValue()), List.of());
                // 필요 수량은 바닐라 개수 표시를 쓴다 (최대 스택을 넘으면 그 한도까지만 보인다).
                material.setAmount(Math.max(1, Math.min(material.getMaxStackSize(), entry.getValue())));
                if (have < entry.getValue()) {
                    shortModel(material, layout, entry.getKey());
                }
                contents[slots.inputs().get(slot++)] = material;
            }
            drawOutput(contents, layout, session, status, selected);
            fill(contents, slots.progress(), progress(layout, session, status, selected));
            engine.blueprintStatus(player, session).ifPresent(blueprint -> {
                fill(contents, slots.blueprint(), button(layout, "blueprint",
                        line(displayName(selected.blueprint().orElseThrow()), EMPHASIS),
                        blueprintLore(blueprint)));
                fill(contents, slots.protect(), button(layout, session.protect() ? "protect-on" : "protect-off",
                        name(session.protect() ? "workbench.blueprint.menu.protect-on" : "workbench.blueprint.menu.protect-off",
                                session.protect() ? OK : BAD),
                        LoreTable.of(List.of(new Line(say("workbench.blueprint.menu.owned", NamedTextColor.GRAY),
                                say("workbench.blueprint.menu.protect-count", NamedTextColor.WHITE, "count", blueprint.tickets()))))));
            });
            boolean favorite = session.quick().favorite(selected.id());
            var star = button(layout, favorite ? "favorite-on" : "favorite-off",
                    name(favorite ? "workbench.menu.favorite-remove" : "workbench.menu.favorite-add", FAVORITE), List.of());
            fill(contents, slots.favorite(), star);
        }
        int filled = (int) Math.floor(status.progress() * slots.bar().size());
        for (int i = 0; i < slots.bar().size(); i++) {
            var bar = button(layout, i < filled ? "bar-filled" : "bar-empty", Component.text(" "), List.of());
            bar.editMeta(meta -> meta.setHideTooltip(true));
            contents[slots.bar().get(i)] = bar;
        }
        fill(contents, slots.info(), button(layout, "info", Component.text(session.placed().station().name()),
                LoreTable.of(List.of(line("info-label", say("workbench.menu.info", NamedTextColor.WHITE,
                        "profession", session.profession().name(), "grade", session.grade().label()))))));

        // 시작·중단이 같은 칸이면 상태에 맞는 버튼 하나를 보여 준다.
        boolean running = status.state().equals("running");
        var start = startButton(layout, player, session, status, selected, running);
        var stop = button(layout, "stop", name("workbench.menu.stop", BAD, "action", session.action(messages)), List.of());
        fillButton(contents, layout, slots.stop(), stop);
        fillButton(contents, layout, running ? slots.start().stream().filter(slot -> !slots.stop().contains(slot)).toList()
                : slots.start(), start);
        fill(contents, slots.close(), button(layout, "close", name("workbench.menu.close", null), List.of()));
    }

    /** 진행 화살표: 지금 상태와 진행 시간 또는 멈춘 이유. 결과 칸이 여러 개인 재활용은 이번 작업의 성공과 실패도 보인다. */
    private ItemStack progress(WorkbenchLayout layout, WorkbenchSession session, WorkbenchStatus status, Recipe selected) {
        var lore = new ArrayList<Component>();
        Component title;
        switch (status.state()) {
            case "running" -> {
                title = name("workbench.state.running", EMPHASIS, "action", session.action(messages));
                lore.addAll(LoreTable.of(List.of(line("progress-label", say("workbench.menu.progress", NamedTextColor.WHITE,
                        "elapsed", String.format("%.1f", status.elapsedSeconds()),
                        "cycle", String.format("%.1f", status.cycleSeconds()))))));
            }
            case "stopped" -> {
                if (status.reason().equals("completed")) {
                    title = name("workbench.menu.completed-title", OK, "action", session.action(messages));
                } else {
                    title = name("workbench.menu.stopped-title", BAD, "action", session.action(messages));
                    // 직접 멈춘 작업에는 이유를 적지 않는다
                    if (!status.reason().equals("stopped")) {
                        lore.addAll(LoreTable.of(List.of(line("stopped-reason",
                                say("workbench.reason." + status.reason().replace('_', '-'), BAD)))));
                    }
                }
            }
            default -> title = name("workbench.state.idle", EMPHASIS);
        }
        if (selected.rewardTable() && !status.state().equals("idle")) {
            var work = new ArrayList<>(List.of(
                    line("succeeded", say("workbench.menu.times", NamedTextColor.WHITE, "count", status.produced())),
                    line("failed", say("workbench.menu.times", NamedTextColor.WHITE, "count", status.failed()))));
            if (messages.showsChances() && session.rewardBonus() != 0) {
                work.add(line("reward-bonus", say("workbench.menu.reward-bonus-value", NamedTextColor.WHITE,
                        "bonus", format(session.rewardBonus()))));
            }
            lore.addAll(thisWork(session, work, !lore.isEmpty()));
        }
        return button(layout, "progress", title, lore);
    }

    /** "이번 제작" 묶음. 위에 다른 설명이 있으면 한 줄 띄운다. */
    private List<Component> thisWork(WorkbenchSession session, List<Line> lines, boolean below) {
        var lore = new ArrayList<Component>();
        if (below) {
            lore.add(Component.empty());
        }
        lore.add(say("workbench.menu.this-work", NamedTextColor.GRAY, "action", session.action(messages)));
        lore.addAll(LoreTable.of(lines));
        return lore;
    }

    /**
     * 시작 버튼. 지금 시작할 수 없으면 비활성 그림과 이유를 보인다: 레시피를 고르지 않음, 등급이 모자람, 재료·이용료·자리·도면이 모자람.
     * 서버는 시작할 때 다시 확인한다.
     */
    private ItemStack startButton(WorkbenchLayout layout, Player player, WorkbenchSession session, WorkbenchStatus status,
                                  Recipe selected, boolean running) {
        if (selected == null) {
            return button(layout, "start-disabled", name("workbench.menu.select-first", MUTED), List.of());
        }
        if (!session.unlocked(selected)) {
            return button(layout, "start-disabled", name("workbench.menu.start-disabled", BAD, "action", session.action(messages)),
                    LoreTable.of(grade(session, selected)));
        }
        var blocked = running ? List.<StopReason>of() : engine.blockedReasons(player);
        if (!blocked.isEmpty()) {
            var reasons = blocked.stream().map(WorkbenchMenu::blockedText).distinct()
                    .map(key -> new Line(say(key, NamedTextColor.WHITE), Component.empty())).toList();
            return button(layout, "start-disabled", name("workbench.menu.start-disabled", BAD, "action", session.action(messages)),
                    LoreTable.tree(reasons).stream().map(Line::label).toList());
        }
        return button(layout, "start", name("workbench.menu.start", OK, "action", session.action(messages)),
                LoreTable.of(costs(session, status, selected)));
    }

    /** 시작 버튼에 적는 이유. 망치는 재료 칸에 함께 보이므로 재료로 적는다. */
    static String blockedText(StopReason reason) {
        return switch (reason) {
            case NO_MATERIALS, NO_HAMMER -> "workbench.menu.blocked-materials";
            case NO_MONEY -> "workbench.menu.blocked-money";
            case NO_SPACE -> "workbench.menu.blocked-space";
            case NO_BLUEPRINT -> "workbench.menu.blocked-blueprint";
            case NO_PROTECTION -> "workbench.menu.blocked-protection";
            default -> "workbench.menu.blocked-tool";
        };
    }

    /**
     * 결과 칸. 확률 보상 레시피(재활용)는 나올 물건을 한 칸에 하나씩 개수, 확률과 함께 보이고 남는 칸은 비운다. 그 밖에는 결과물 하나를
     * 이번 작업의 생산 수와 함께 보인다.
     */
    private void drawOutput(ItemStack[] contents, WorkbenchLayout layout, WorkbenchSession session, WorkbenchStatus status,
                            Recipe selected) {
        var slots = layout.production().output();
        if (selected.rewardTable() && slots.size() > 1) {
            var outputs = outputs(session, selected);
            for (int i = 0; i < Math.min(slots.size(), outputs.size()); i++) {
                contents[slots.get(i)] = named(item(outputs.get(i).item()), null, obtained(outputs.subList(i, i + 1)));
            }
            return;
        }
        var outputLore = new ArrayList<Component>();
        if (!selected.rewardTable()) {
            outputLore.addAll(obtained(outputs(session, selected).stream()
                    .filter(output -> output.item().equals(selected.iconItem())).toList()));
        }
        outputLore.addAll(thisWork(session, List.of(
                selected.rewardTable()
                        ? line("succeeded", say("workbench.menu.times", NamedTextColor.WHITE, "count", status.produced()))
                        : line("produced", say("workbench.menu.output-amount", NamedTextColor.WHITE, "amount", status.produced())),
                line("failed", say("workbench.menu.times", NamedTextColor.WHITE, "count", status.failed()))),
                !outputLore.isEmpty()));
        // 잠긴 품목도 결과물 아이콘은 그대로 두고 조건만 덧붙인다.
        var grade = grade(session, selected);
        if (!grade.isEmpty()) {
            outputLore.add(Component.empty());
            outputLore.addAll(LoreTable.of(grade));
        }
        var output = named(item(selected.iconItem()), null, outputLore);
        output.setAmount(Math.max(1, Math.min(output.getMaxStackSize(), status.produced())));
        fill(contents, slots, output);
    }

    /** 고른 레시피의 제작 시간과 이용료 (이용료가 없으면 시간만). */
    private List<Line> costs(WorkbenchSession session, WorkbenchStatus status, Recipe selected) {
        var lines = new ArrayList<Line>();
        lines.add(new Line(say("workbench.menu.recipe-time", NamedTextColor.GRAY, "action", session.action(messages)), say("workbench.menu.recipe-time-value", NamedTextColor.WHITE,
                "seconds", format(status.cycleSeconds()))));
        if (selected.fee() > 0) {
            lines.add(line("recipe-fee", say("workbench.menu.recipe-fee-value", NamedTextColor.WHITE, "fee", selected.fee())));
        }
        return lines;
    }

    /** 도면 상태 칸 설명: 보유 장수와 다음에 쓸 도면의 남은 기회. 도면이 없으면 보유 0장만 적는다. */
    private List<Component> blueprintLore(BlueprintItems.Status status) {
        var lines = new ArrayList<Line>();
        lines.add(new Line(say("workbench.blueprint.menu.owned", NamedTextColor.GRAY), say("workbench.blueprint.menu.owned-count",
                status.owned() == 0 ? BAD : NamedTextColor.WHITE, "count", status.owned())));
        if (status.owned() > 0) {
            lines.add(new Line(say("workbench.blueprint.menu.next", NamedTextColor.GRAY),
                    say("workbench.menu.times", NamedTextColor.WHITE, "count", status.next())));
        }
        return LoreTable.of(lines);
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
                    name(emptyKey(holder.filter), BODY), List.of()));
        }
        Object[] position = {"page", holder.page + 1, "pages", pages};
        fillButton(contents, layout, slots.back(), button(layout, "back", name("workbench.menu.back", null), List.of()));
        fill(contents, slots.prev(), button(layout, "prev", name("workbench.menu.prev", null), List.of()));
        fill(contents, slots.next(), button(layout, "next", name("workbench.menu.next", null), List.of()));
        fill(contents, slots.page(), button(layout, "page", name("workbench.menu.page", null, position), List.of()));
        filterButton(contents, holder, slots.filterAll(), RecipeFilter.ALL, "filter-all",
                "workbench.menu.filter-all", session);
        filterButton(contents, holder, slots.filterFavorites(), RecipeFilter.FAVORITES, "filter-favorites",
                "workbench.menu.filter-favorites", session);
        filterButton(contents, holder, slots.filterCraftable(), RecipeFilter.CRAFTABLE, "filter-craftable",
                "workbench.menu.filter-craftable", session);
    }

    /** @param icon 배치 파일의 버튼 아이콘 키, label 문구 키 */
    private void filterButton(ItemStack[] contents, Holder holder, List<Integer> slots, RecipeFilter filter, String icon,
                              String label, WorkbenchSession session) {
        boolean active = holder.filter == filter;
        var stack = button(holder.layout, active ? icon + "-active" : icon, name(label, active ? OK : EMPHASIS, "action", session.action(messages)), List.of());
        if (active) {
            stack.editMeta(meta -> meta.setEnchantmentGlintOverride(true));
        }
        fillButton(contents, holder.layout, slots, stack);
    }

    private static String emptyKey(RecipeFilter filter) {
        return switch (filter) {
            case FAVORITES -> "workbench.menu.empty-favorites";
            case CRAFTABLE -> "workbench.menu.empty-craftable";
            default -> "workbench.menu.empty-all";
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
        } else if (slots.protect().contains(slot)) {
            if (session.production().recipe().filter(r -> r.blueprint().isPresent()).isPresent()) {
                engine.toggleProtection(player);
            }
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
            if (holder.picker != null) {
                holder.picker.back(player);
                return;
            }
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
            } else if (holder.picker != null) {
                holder.picker.picked(player, recipe, shift(click));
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
            if (holder.picker == null) {
                engine.screenClosed(id);
            } else if (event.getPlayer() instanceof Player player) {
                holder.picker.closed(player);
            }
        }
    }

    /** 필요 등급 (생산할 수 있으면 빈 목록). */
    private List<Line> grade(WorkbenchSession session, Recipe recipe) {
        if (session.unlocked(recipe)) {
            return List.of();
        }
        // 작업대와 품목의 조건 가운데 더 높은 등급 (번호가 작을수록 높다).
        int rank = Math.min(session.placed().station().minRank(), recipe.unlockRank());
        return rank == Recipe.ANY_RANK ? List.of() : List.of(line("recipe-grade",
                say("workbench.menu.recipe-grade-value", BAD, "grade", ProfessionalGrade.ofNumber(rank).label())));
    }

    /**
     * 획득 아이템 하나.
     *
     * @param count 한 번에 나올 수 있는 최대 개수
     * @param rate  나올 확률(%, 등급·작업대·버프 포함). 재활용은 판정 한 번의 확률이다. 100이면 항상 나온다
     */
    record Output(String item, int count, double rate) {}

    static List<Output> outputs(WorkbenchSession session, Recipe recipe) {
        if (recipe.rewardTable()) {
            return recipe.rewards().stream().map(reward -> new Output(reward.item(), reward.rolls(),
                    CraftRoll.rewardChance(reward, session.rewardBonus()))).toList();
        }
        double rate = session.successRate(recipe);
        return recipe.outputs().entrySet().stream()
                .map(output -> new Output(output.getKey(), output.getValue(), rate)).toList();
    }

    /** 나올 개수: "0-1", 항상 나오면 "1". */
    static String count(Output output) {
        return (output.rate() >= 100 ? "" : "0-") + output.count();
    }

    /** 획득 아이템의 개수: "0-1개", 항상 나오면 "1개". 확률을 보이는 설정이면 "0-1개 | 70%"이고 |가 같은 세로 위치에 온다. */
    private List<Component> amounts(List<Output> outputs) {
        var lines = outputs.stream().map(output -> new Line(
                say("workbench.menu.output-amount", NamedTextColor.WHITE,
                        "amount", count(output)),
                // 소수점은 버린다 (99.9%가 100%로 보이지 않게)
                output.rate() >= 100 || !messages.showsChances() ? Component.empty() : line("| ", NamedTextColor.GRAY).append(say(
                        "workbench.menu.output-rate", NamedTextColor.WHITE,
                        "rate", (int) Math.floor(output.rate() + 1e-9))))).toList();
        return LoreTable.aligned(lines, TextWidth.column(LoreTable.widths(lines), 4));
    }

    /** 결과 칸의 "└ 획득 | 0-1개". */
    private List<Component> obtained(List<Output> outputs) {
        return LoreTable.of(amounts(outputs).stream().map(amount -> line("output-label", amount)).toList());
    }

    /** 이름이 문구 {@code workbench.menu.<key>}인 줄. */
    private Line line(String key, Component value) {
        return new Line(say("workbench.menu." + key, NamedTextColor.GRAY), value);
    }

    private ItemStack recipeIcon(WorkbenchLayout layout, Player player, WorkbenchSession session, Recipe recipe,
                                 boolean selected, Row row) {
        boolean unlocked = session.unlocked(recipe);
        boolean favorite = session.quick().favorite(recipe.id());
        // 재료(가진 수/필요 수), 획득 아이템(개수), 잠겼을 때 등급만 보인다 (specs/ui/workbench-ui.md 툴팁 형식).
        var lore = new ArrayList<Component>();
        var needs = new java.util.LinkedHashMap<>(recipe.inputs());
        recipe.hammer().ifPresent(hammer -> needs.merge(hammer.item(), 1, Integer::sum));
        recipe.blueprint().ifPresent(id -> needs.merge(id, 1, Integer::sum));
        var inputs = new ArrayList<Line>();
        needs.forEach((id, need) -> {
            int have = count(player, id);
            var color = have >= need ? OK : BAD;
            inputs.add(new Line(line(displayName(id), NamedTextColor.WHITE),
                    say("workbench.menu.recipe-input", color, "have", have, "count", need)));
        });
        // 두 묶음의 수가 같은 세로 위치에서 시작한다
        var inputLines = LoreTable.tree(inputs);
        var outputs = outputs(session, recipe);
        var amounts = amounts(outputs);
        var outputLines = LoreTable.tree(java.util.stream.IntStream.range(0, outputs.size()).mapToObj(i ->
                new Line(line(displayName(outputs.get(i).item()), NamedTextColor.WHITE), amounts.get(i))).toList());
        var widths = new ArrayList<>(LoreTable.widths(inputLines));
        widths.addAll(LoreTable.widths(outputLines));
        int column = TextWidth.column(widths, 8);
        lore.add(say("workbench.menu.recipe-inputs", NamedTextColor.GRAY));
        lore.addAll(LoreTable.aligned(inputLines, column));
        lore.add(Component.empty());
        lore.add(say("workbench.menu.recipe-outputs", NamedTextColor.GRAY));
        lore.addAll(LoreTable.aligned(outputLines, column));
        var grade = grade(session, recipe);
        if (!grade.isEmpty()) {
            lore.add(Component.empty());
            lore.addAll(LoreTable.of(grade));
        }
        // 선택(초록 이름과 반짝임)과 즐겨찾기(금색 ★)는 서로 독립이다.
        var color = !unlocked ? MUTED : selected ? SELECTED : EMPHASIS;
        var item = session.profession().title(recipe, displayName(recipe.iconItem()));
        var title = (unlocked ? Component.text(item, color) : name("workbench.menu.recipe-locked", color, "recipe", item))
                .decoration(TextDecoration.ITALIC, false);
        if (favorite) {
            title = name("workbench.menu.favorite-mark", FAVORITE).decoration(TextDecoration.ITALIC, false).append(title);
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

    /** 버튼을 칸마다 놓는다. blank-model이 있으면 가운데 칸만 아이콘을 보이고 나머지는 이름과 설명만 남긴다. */
    private static void fillButton(ItemStack[] contents, WorkbenchLayout layout, List<Integer> slots, ItemStack stack) {
        fill(contents, slots, stack);
        var blank = layout.blankModel().isEmpty() ? null : NamespacedKey.fromString(layout.blankModel());
        if (blank == null) {
            return;
        }
        for (int i = 0; i < slots.size(); i++) {
            if (i != slots.size() / 2) {
                contents[slots.get(i)].editMeta(meta -> meta.setItemModel(blank));
            }
        }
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

    /** 가방과 조리대에 올려 둔 것을 합친 개수. */
    private int count(Player player, String id) {
        int total = engine.stock(player.getUniqueId()).map(stock -> stock.owned().getOrDefault(id, 0)).orElse(0);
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

    /**
     * 화면 문구 (messages.yml의 workbench.menu.*). 색은 화면 규칙(코드)이 정하고, 문구 파일에 MiniMessage 색을 적으면
     * 그 색이 우선한다.
     */
    private Component name(String key, TextColor color, Object... placeholders) {
        return messages.get(key, placeholders).colorIfAbsent(color);
    }

    /** 설명 줄 문구 (기울임 없음). */
    private Component say(String key, TextColor color, Object... placeholders) {
        return name(key, color, placeholders).decoration(TextDecoration.ITALIC, false);
    }

    private static Component line(String text, TextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    private static String format(double value) {
        return value == Math.floor(value) ? String.valueOf((long) value) : String.format("%.1f", value);
    }
}
