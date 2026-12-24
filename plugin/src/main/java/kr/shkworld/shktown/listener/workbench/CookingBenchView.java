package kr.shkworld.shktown.listener.workbench;

import kr.shkworld.shktown.core.license.ProfessionalGrade;
import kr.shkworld.shktown.core.workbench.BenchClicks;
import kr.shkworld.shktown.core.workbench.BenchDiagnosis;
import kr.shkworld.shktown.core.workbench.BenchScreens;
import kr.shkworld.shktown.core.workbench.BenchSlots;
import kr.shkworld.shktown.core.workbench.BoardInput;
import kr.shkworld.shktown.core.workbench.Production;
import kr.shkworld.shktown.core.workbench.Recipe;
import kr.shkworld.shktown.core.workbench.StopReason;
import kr.shkworld.shktown.core.workbench.WorkbenchStatus;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.workbench.CookingBench;
import kr.shkworld.shktown.service.workbench.PlayerStock;
import kr.shkworld.shktown.service.workbench.RecipeFill;
import kr.shkworld.shktown.service.workbench.RecipeList;
import kr.shkworld.shktown.service.workbench.ResultText;
import kr.shkworld.shktown.service.workbench.SlotStock;
import kr.shkworld.shktown.service.workbench.WorkbenchEngine;
import kr.shkworld.shktown.service.workbench.WorkbenchSession;
import kr.shkworld.shktown.service.workbench.WorkbenchView;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 요리 조리대 화면 (COOK-REQ-011·012). 재료·석탄·그릇은 화면 칸에 직접 올려 두고, 결과물은 결과 칸에서 꺼낸다. 칸의 아이템은
 * 엔진의 {@link SlotStock}이 관리하므로 화면이 닫히거나 접속을 끊거나 죽으면 엔진이 투입물을 돌려준다 (COOK-REQ-013, 이 화면은
 * 그 일을 하지 않는다). 레시피는 올려 둔 재료로 정해지고, 진행·판정·경험치는 모두 엔진의 기존 주기 처리다.
 *
 * <p>[임시] 칸 배치와 모양은 바닐라 상자에 맞춘 임시 구성이다 ({@link BenchSlots}). UI/UX가 시안을 확정하면 이 화면의
 * {@code draw*} 메서드와 {@code BenchSlots.plan}만 바꾼다.
 *
 * <p>클릭 규칙은 {@link BenchClicks}: 결과 칸에는 아무것도 놓을 수 없고, 재료 칸에는 그 칸에 맞는 아이템만 놓을 수 있으며,
 * 숫자 키·더블클릭 수집·장식 칸 조작은 막는다. 칸이 바뀐 뒤의 처리는 한 틱 뒤에 한다 (이벤트 시점에는 아직 칸이 바뀌지 않았다).
 */
public final class CookingBenchView implements WorkbenchView, Listener {
    private static final TextColor BODY = TextColor.color(0xBFB39A);
    private static final TextColor OK = TextColor.color(0x74D792);
    private static final TextColor BAD = TextColor.color(0xE58790);
    private static final TextColor HINT = TextColor.color(0xD8C7A5);
    private static final TextColor EMPHASIS = TextColor.color(0xF3EBDC);

    private final JavaPlugin plugin;
    private final Messages messages;
    private final WorkbenchEngine engine;
    private final CookingBench bench;
    private final RecipeList list;
    private final ResultText results;
    private final BenchScreens<Holder> screens = new BenchScreens<>();
    private final Map<String, ItemStack> icons = new HashMap<>();

    public CookingBenchView(JavaPlugin plugin, Messages messages, WorkbenchEngine engine, CookingBench bench, RecipeList list) {
        this.plugin = plugin;
        this.messages = messages;
        this.engine = engine;
        this.bench = bench;
        this.list = list;
        this.results = new ResultText(messages);
    }

    private static final class Holder implements InventoryHolder {
        private final BenchSlots.Rules rules;
        private Inventory inventory;
        private SlotStock stock;
        /** 재료 변경 처리를 이미 한 틱 뒤로 예약했다 (같은 틱의 여러 클릭을 한 번에 처리한다). */
        private boolean pending;
        /** 예약한 처리에 조리대 칸 변경이 들어 있다 (내 인벤토리·커서만 바뀌었으면 투입물 기록만 새로 남긴다). */
        private boolean slotsTouched;
        /** 마지막으로 그린 상태 표시의 요약: 같으면 다시 보내지 않는다. */
        private String drawn = "";
        /** 목록에서 고른 레시피. 올린 재료가 이 레시피의 일부이면 모자란 재료를 이 레시피로 알려 준다. */
        private Recipe wanted;
        private String title = "";

        private Holder(BenchSlots.Rules rules) {
            this.rules = rules;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    // ---- WorkbenchView ----

    @Override
    public void open(Player player, WorkbenchSession session) {
        var id = player.getUniqueId();
        BenchSlots.Rules rules;
        try {
            rules = bench.rules(session);
        } catch (IllegalArgumentException e) {
            plugin.getLogger().warning("[조리대] 화면을 구성하지 못했습니다: " + session.placed().station().id() + ": " + e.getMessage());
            messages.send(player, "workbench.bench.unavailable");
            engine.close(id, StopReason.CLOSED, false);
            return;
        }
        var holder = new Holder(rules);
        var title = title(session);
        holder.title = legacy(title);
        holder.inventory = player.getServer().createInventory(holder, BenchSlots.SIZE, title);
        var slots = rules.slots();
        holder.stock = new SlotStock(holder.inventory, slots.inputSlots(), slots.resultSlots(), new PlayerStock(player));
        if (!engine.attachStock(player, holder.stock)) {
            // 접속 직후 이전 투입물을 돌려받는 중이다: 새 투입을 받지 않고 닫는다
            messages.send(player, "workbench.bench.busy");
            engine.close(id, StopReason.CLOSED, false);
            return;
        }
        drawStatic(holder);
        if (player.openInventory(holder.inventory) == null) {
            engine.close(id, StopReason.CLOSED, false);
            return;
        }
        screens.opened(id, holder);
    }

    @Override
    public void update(Player player, WorkbenchSession session, WorkbenchStatus status) {
        screens.current(player.getUniqueId()).ifPresent(holder -> {
            redraw(player, session, holder);
            retitle(player, session, holder);
        });
    }

    /** 방금 끝난 결과가 있으면 그 문구, 아니면 조리대 이름. */
    private Component title(WorkbenchSession session) {
        return session.result().map(result -> results.title(session, result))
                .orElseGet(() -> messages.get("workbench.menu.title", "station", session.placed().station().name()));
    }

    @SuppressWarnings("deprecation") // 열린 창의 제목을 바꾸는 Paper API는 문자열을 받는 이 메서드뿐이다.
    private void retitle(Player player, WorkbenchSession session, Holder holder) {
        var title = legacy(title(session));
        var view = player.getOpenInventory();
        if (!title.equals(holder.title) && view.getTopInventory().getHolder() == holder) {
            view.setTitle(title);
            holder.title = title;
        }
    }

    private static String legacy(Component component) {
        return LegacyComponentSerializer.legacySection().serialize(component);
    }

    // ---- 전체 레시피 목록 ----

    /**
     * 전체 레시피 목록을 연다. 올려 둔 재료는 조리대 칸에 그대로 있고 진행도 이어진다. 커서에 물건을 들고 있으면 열지 않는다
     * (창이 바뀌면 서버가 커서 물건을 가방에 넣거나 떨어뜨린다).
     */
    private void openList(Player player, Holder holder) {
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            var session = engine.session(player.getUniqueId()).orElse(null);
            if (session == null || !isCurrent(player, holder) || !player.getItemOnCursor().isEmpty()
                    || player.getOpenInventory().getTopInventory() != holder.inventory) {
                return;
            }
            screens.willClose(holder);
            if (!list.openList(player, session, new ListPicker(holder))) {
                screens.closeSkipped(holder);
                if (player.getOpenInventory().getTopInventory() != holder.inventory) {
                    listClosed(player, holder);
                }
            }
        });
    }

    /** 목록에서 조리대 화면으로 돌아온다. */
    private void reopen(Player player, Holder holder) {
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            var session = engine.session(player.getUniqueId()).orElse(null);
            if (session == null || !isCurrent(player, holder) || !list.showingList(player.getUniqueId())) {
                return;
            }
            list.leaveList(player);
            if (player.openInventory(holder.inventory) == null) {
                listClosed(player, holder);
                return;
            }
            holder.drawn = "";
            holder.title = legacy(messages.get("workbench.menu.title", "station", session.placed().station().name()));
            redraw(player, session, holder);
            retitle(player, session, holder);
        });
    }

    /** 조리대 화면으로 돌아가지 않고 끝났다: 세션을 닫으면 엔진이 올려 둔 것을 모두 돌려준다. */
    private void listClosed(Player player, Holder holder) {
        if (screens.closedByPlayer(player.getUniqueId(), holder)) {
            engine.screenClosed(player.getUniqueId());
        }
    }

    private final class ListPicker implements RecipeList.Picker {
        private final Holder holder;

        private ListPicker(Holder holder) {
            this.holder = holder;
        }

        @Override
        public void picked(Player player, Recipe recipe, boolean all) {
            var session = engine.session(player.getUniqueId()).orElse(null);
            if (session == null || !isCurrent(player, holder)) {
                return;
            }
            if (!session.unlocked(recipe)) {
                engine.refuseLocked(player, recipe);
                return;
            }
            if (!RecipeFill.fill(player, holder.stock, recipe, holder.rules::slotsAccepting, all)) {
                messages.send(player, "workbench.fill-no-room");
                return;
            }
            holder.wanted = recipe;
            changed(player, holder);
            reopen(player, holder);
        }

        @Override
        public void back(Player player) {
            reopen(player, holder);
        }

        @Override
        public void closed(Player player) {
            listClosed(player, holder);
        }
    }

    /** 엔진이 세션을 닫는다: 투입물은 엔진이 이미 돌려줬으므로 화면만 닫고, 이어서 오는 닫힘 이벤트는 무시한다. */
    @Override
    public void close(Player player, StopReason reason) {
        var holder = screens.closedByEngine(player.getUniqueId()).orElse(null);
        if (holder == null) {
            return;
        }
        if (player.getOpenInventory().getTopInventory().getHolder() == holder) {
            screens.willClose(holder);
            player.closeInventory();
            screens.closeSkipped(holder);
        }
    }

    // ---- 이벤트 ----

    @EventHandler(priority = EventPriority.LOWEST)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Holder holder)) {
            return;
        }
        if (!(event.getWhoClicked() instanceof Player player) || !isCurrent(player, holder)) {
            event.setCancelled(true);
            return;
        }
        var clicked = event.getClickedInventory();
        if (clicked == holder.inventory && event.getSlot() == BenchSlots.LIST) {
            event.setCancelled(true);
            openList(player, holder);
            return;
        }
        var location = clicked == null ? BenchClicks.Location.OUTSIDE
                : clicked == holder.inventory ? BenchClicks.Location.TOP : BenchClicks.Location.BOTTOM;
        var verdict = BenchClicks.click(holder.rules, location, event.getSlot(), action(event.getAction()),
                CustomItems.id(event.getCursor()));
        switch (verdict) {
            case DENY -> event.setCancelled(true);
            case SHIFT_IN -> {
                event.setCancelled(true);
                shiftIn(player, holder, clicked, event.getSlot());
            }
            // 내 인벤토리·바깥 클릭도 커서 내용을 바꾸므로 투입물 기록을 맞춘다 (칸에서 집어 든 재료는 기록에 남는다, QA 2026-12-20)
            case ALLOW -> changed(player, holder, location == BenchClicks.Location.TOP);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrag(InventoryDragEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Holder holder)) {
            return;
        }
        int size = holder.inventory.getSize();
        var topSlots = event.getRawSlots().stream().filter(slot -> slot < size).toList();
        if (topSlots.isEmpty()) { // 내 인벤토리 안에서만 나눠 놓는다: 커서가 줄었으니 기록만 맞춘다
            if (event.getWhoClicked() instanceof Player player && isCurrent(player, holder)) {
                changed(player, holder, false);
            }
            return;
        }
        if (!(event.getWhoClicked() instanceof Player player) || !isCurrent(player, holder)
                || !BenchClicks.drag(holder.rules, topSlots, CustomItems.id(event.getOldCursor()))) {
            event.setCancelled(true);
            return;
        }
        changed(player, holder);
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (event.getInventory().getHolder() instanceof Holder holder
                && screens.closedByPlayer(event.getPlayer().getUniqueId(), holder)) {
            engine.screenClosed(event.getPlayer().getUniqueId());
        }
    }

    private boolean isCurrent(Player player, Holder holder) {
        return screens.current(player.getUniqueId()).filter(current -> current == holder).isPresent();
    }

    private static BenchClicks.Action action(InventoryAction action) {
        return switch (action) {
            case PICKUP_ALL, PICKUP_HALF, PICKUP_SOME, PICKUP_ONE -> BenchClicks.Action.PICKUP;
            case PLACE_ALL, PLACE_SOME, PLACE_ONE -> BenchClicks.Action.PLACE;
            case SWAP_WITH_CURSOR -> BenchClicks.Action.SWAP;
            case MOVE_TO_OTHER_INVENTORY -> BenchClicks.Action.SHIFT;
            case COLLECT_TO_CURSOR -> BenchClicks.Action.COLLECT;
            default -> BenchClicks.Action.OTHER;
        };
    }

    /**
     * 내 인벤토리에서 Shift 클릭: 바닐라는 아무 빈 칸에 넣어 버리므로 취소하고, 그 아이템을 받는 재료 칸에만 직접 옮긴다.
     * 다 못 넣으면 넣은 만큼만 옮기고 나머지는 원래 자리에 둔다.
     */
    private void shiftIn(Player player, Holder holder, Inventory source, int slot) {
        var stack = source.getItem(slot);
        if (stack == null || stack.isEmpty()) {
            return;
        }
        var targets = holder.rules.slotsAccepting(CustomItems.id(stack));
        var cells = new ArrayList<BenchClicks.Cell>();
        for (int target : targets) {
            var there = holder.inventory.getItem(target);
            boolean empty = there == null || there.isEmpty();
            cells.add(new BenchClicks.Cell(target, empty, !empty && there.isSimilar(stack), empty ? 0 : there.getAmount()));
        }
        int moved = 0;
        for (var move : BenchClicks.shift(cells, stack.getAmount(), stack.getMaxStackSize())) {
            var there = holder.inventory.getItem(move.slot());
            if (there == null || there.isEmpty()) {
                var part = stack.clone();
                part.setAmount(move.add());
                holder.inventory.setItem(move.slot(), part);
            } else {
                there.setAmount(there.getAmount() + move.add());
                holder.inventory.setItem(move.slot(), there);
            }
            moved += move.add();
        }
        if (moved == 0) {
            return;
        }
        if (moved >= stack.getAmount()) {
            source.setItem(slot, null);
        } else {
            var rest = stack.clone();
            rest.setAmount(stack.getAmount() - moved);
            source.setItem(slot, rest);
        }
        changed(player, holder);
    }

    /** 조리대 칸이 바뀌었다: 한 틱 뒤 (칸이 실제로 바뀐 뒤) 처리하도록 예약한다. */
    private void changed(Player player, Holder holder) {
        changed(player, holder, true);
    }

    /** @param slots 조리대 칸이 바뀌었다 (false = 내 인벤토리·커서만 바뀌었다) */
    private void changed(Player player, Holder holder, boolean slots) {
        holder.slotsTouched |= slots;
        if (holder.pending) {
            return;
        }
        holder.pending = true;
        plugin.getServer().getScheduler().runTask(plugin, () -> inputsChanged(player, holder));
    }

    private void inputsChanged(Player player, Holder holder) {
        holder.pending = false;
        boolean slots = holder.slotsTouched;
        holder.slotsTouched = false;
        if (!player.isOnline() || !isCurrent(player, holder)) {
            return;
        }
        var session = engine.session(player.getUniqueId()).orElse(null);
        if (session == null) {
            return;
        }
        holder.stock.changed(); // 투입물 기록을 새로 남긴다 (서버가 죽어도 돌려줄 수 있게)
        if (!slots) {
            return;
        }
        bench.inputsChanged(player, session, holder.stock);
        redraw(player, session, holder);
        player.updateInventory();
    }

    // ---- 그리기 ----

    /** 열 때 한 번 그리는 고정 요소: 장식 칸, 사용 방법, 칸 이름표. 재료·결과 칸에는 아무것도 두지 않는다. */
    private void drawStatic(Holder holder) {
        var slots = holder.rules.slots();
        var filler = filler();
        for (int slot = 0; slot < BenchSlots.SIZE; slot++) {
            if (slots.role(slot) == BenchSlots.Role.NONE) {
                holder.inventory.setItem(slot, filler);
            }
        }
        holder.inventory.setItem(BenchSlots.HELP, help(slots.kind()));
        holder.inventory.setItem(BenchSlots.LIST, named(new ItemStack(Material.KNOWLEDGE_BOOK),
                text("workbench.menu.open-list", EMPHASIS), List.of()));
        for (int slot : slots.inputSlots()) {
            holder.inventory.setItem(slot - 9, label(slots.role(slot)));
        }
        holder.inventory.setItem(BenchSlots.RESULT_LABEL, label(BenchSlots.Role.RESULT, slots.kind()));
    }

    private ItemStack filler() {
        var pane = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        pane.editMeta(meta -> meta.setHideTooltip(true));
        return pane;
    }

    private ItemStack help(BenchSlots.Kind kind) {
        boolean assembly = kind == BenchSlots.Kind.ASSEMBLY;
        var lines = new ArrayList<Component>();
        for (var key : assembly
                ? List.of("workbench.bench.help-assembly-1", "workbench.bench.help-assembly-2", "workbench.bench.help-assembly-3")
                : List.of("workbench.bench.help-furnace-1", "workbench.bench.help-furnace-2", "workbench.bench.help-furnace-3")) {
            lines.add(text(key, BODY));
        }
        lines.add(text("workbench.bench.help-common-1", HINT));
        lines.add(text("workbench.bench.help-common-2", HINT));
        return named(new ItemStack(Material.BOOK), text("workbench.bench.help-title", EMPHASIS), lines);
    }

    private ItemStack label(BenchSlots.Role role) {
        return label(role, BenchSlots.Kind.FURNACE);
    }

    /** 칸 이름표: 칸 바로 위(결과는 칸 옆)에 두고, 이름과 설명에 그 칸의 역할을 적는다. */
    private ItemStack label(BenchSlots.Role role, BenchSlots.Kind kind) {
        return switch (role) {
            case COAL -> named(item(bench.config().coalItem()), text("workbench.bench.slot-coal", EMPHASIS),
                    List.of(text("workbench.bench.slot-coal-tip", BODY)));
            case BOWL -> named(item(bench.config().bowlItem()), text("workbench.bench.slot-bowl", EMPHASIS),
                    List.of(text("workbench.bench.slot-bowl-tip", BODY)));
            case RESULT -> named(new ItemStack(Material.CHEST), text("workbench.bench.slot-result", EMPHASIS),
                    List.of(text(kind == BenchSlots.Kind.ASSEMBLY ? "workbench.bench.slot-result-assembly-tip"
                            : "workbench.bench.slot-result-tip", BODY)));
            default -> named(new ItemStack(Material.WHEAT), text("workbench.bench.slot-ingredient", EMPHASIS),
                    List.of(text("workbench.bench.slot-ingredient-tip", BODY)));
        };
    }

    /** 진행 막대와 상태 표시를 다시 그린다. 바뀐 것이 없으면 보내지 않는다. 재료·결과 칸은 건드리지 않는다. */
    private void redraw(Player player, WorkbenchSession session, Holder holder) {
        var production = session.production();
        boolean running = production.state() == Production.State.RUNNING;
        var status = session.status();
        var diagnosis = wanted(bench.diagnose(session, holder.stock), holder);
        var blocked = !running && diagnosis instanceof BenchDiagnosis.Ready ? engine.blockedReason(player)
                : Optional.<StopReason>empty();
        int total = BenchSlots.PROGRESS.size();
        int filled = running ? Math.min(total, (int) Math.floor(status.progress() * total)) : 0;
        var summary = key(diagnosis) + "|" + production.state() + "|" + filled + "|" + (int) status.elapsedSeconds() + "|" + blocked;
        if (summary.equals(holder.drawn)) {
            return;
        }
        holder.drawn = summary;
        for (int i = 0; i < total; i++) {
            holder.inventory.setItem(BenchSlots.PROGRESS.get(i), progressCell(i < filled, running, status));
        }
        holder.inventory.setItem(BenchSlots.STATUS, statusItem(session, holder, diagnosis, running, blocked));
    }

    /** 고른 레시피의 재료가 모자라면, 비슷한 다른 레시피가 아니라 고른 레시피의 모자란 재료를 알려 준다. */
    private static BenchDiagnosis wanted(BenchDiagnosis diagnosis, Holder holder) {
        boolean lacking = diagnosis instanceof BenchDiagnosis.Empty || diagnosis instanceof BenchDiagnosis.NeedMore
                || diagnosis instanceof BenchDiagnosis.Locked;
        if (holder.wanted == null || !lacking) {
            return diagnosis;
        }
        var owned = holder.stock.owned();
        var missing = BoardInput.missing(holder.wanted, owned);
        return missing.isEmpty() || !holder.wanted.inputs().keySet().containsAll(owned.keySet()) ? diagnosis
                : new BenchDiagnosis.NeedMore(holder.wanted, missing);
    }

    private static String key(BenchDiagnosis diagnosis) {
        return switch (diagnosis) {
            case BenchDiagnosis.Empty e -> "empty";
            case BenchDiagnosis.NoRecipe n -> "none";
            case BenchDiagnosis.Ready r -> "ready:" + r.recipe().id();
            case BenchDiagnosis.Locked l -> "locked:" + l.recipe().id();
            case BenchDiagnosis.NeedMore n -> "need:" + n.recipe().id() + n.missing();
            case BenchDiagnosis.Surplus s -> "surplus:" + s.recipe().id() + s.extra();
        };
    }

    private ItemStack progressCell(boolean filled, boolean running, WorkbenchStatus status) {
        var pane = new ItemStack(filled ? Material.LIME_STAINED_GLASS_PANE : Material.GRAY_STAINED_GLASS_PANE);
        var name = running
                ? text("workbench.menu.progress", filled ? OK : BODY, "elapsed", String.format("%.1f", status.elapsedSeconds()),
                        "cycle", String.format("%.1f", status.cycleSeconds()))
                : text("workbench.state." + status.state(), BODY, "action", messages.get("workbench.action.cooking"));
        return named(pane, name, List.of());
    }

    /** 지금 올린 재료로 무엇이 만들어지는지와, 안 될 때 이유를 알려 주는 상태 표시. */
    private ItemStack statusItem(WorkbenchSession session, Holder holder, BenchDiagnosis diagnosis, boolean running,
                                 Optional<StopReason> blocked) {
        var lore = new ArrayList<Component>();
        switch (diagnosis) {
            case BenchDiagnosis.Empty e -> {
                lore.add(text("workbench.bench.status-empty-tip", BODY));
                return named(new ItemStack(Material.PAPER), text("workbench.bench.status-empty", EMPHASIS), lore);
            }
            case BenchDiagnosis.NoRecipe n -> {
                lore.add(text("workbench.bench.status-none-tip", BODY));
                return named(new ItemStack(Material.RED_STAINED_GLASS_PANE), text("workbench.bench.status-none", BAD), lore);
            }
            case BenchDiagnosis.Locked l -> {
                int rank = Math.min(session.placed().station().minRank(), l.recipe().unlockRank());
                if (rank != Recipe.ANY_RANK) {
                    lore.add(text("workbench.menu.locked-rank", BAD, "grade", ProfessionalGrade.ofNumber(rank).label()));
                }
                return named(new ItemStack(Material.RED_STAINED_GLASS_PANE),
                        text("workbench.bench.status-locked", BAD, "recipe", l.recipe().name()), lore);
            }
            case BenchDiagnosis.NeedMore n -> {
                addResult(lore, n.recipe());
                n.missing().forEach((id, count) -> lore.add(missing(holder, id, count)));
                return named(new ItemStack(Material.YELLOW_STAINED_GLASS_PANE),
                        text("workbench.bench.status-need", HINT, "recipe", n.recipe().name()), lore);
            }
            case BenchDiagnosis.Surplus s -> {
                addResult(lore, s.recipe());
                s.extra().forEach(id -> lore.add(text("workbench.bench.status-surplus-item", BAD, "item", displayName(id))));
                return named(new ItemStack(Material.YELLOW_STAINED_GLASS_PANE),
                        text("workbench.bench.status-surplus", HINT, "recipe", s.recipe().name()), lore);
            }
            case BenchDiagnosis.Ready r -> {
                var recipe = r.recipe();
                addResult(lore, recipe);
                if (running) {
                    lore.add(text(messages.showsChances() ? "workbench.bench.status-running-chance"
                            : "workbench.bench.status-running-time", BODY, "cycle", format(session.cycleTicks(recipe) / 20.0),
                            "rate", format(session.successRate(recipe))));
                    lore.add(text("workbench.bench.status-running-warn", HINT));
                    return named(new ItemStack(Material.CLOCK),
                            text("workbench.bench.status-running", OK, "recipe", recipe.name()), lore);
                }
                if (blocked.filter(reason -> reason == StopReason.NO_SPACE).isPresent()) {
                    lore.add(text("workbench.bench.status-full-tip", BODY));
                    return named(new ItemStack(Material.RED_STAINED_GLASS_PANE), text("workbench.bench.status-full", BAD), lore);
                }
                if (blocked.isPresent()) {
                    lore.add(text("workbench.bench.status-blocked-reason", BAD, "reason", plain(messages.get(
                            "workbench.reason." + blocked.get().name().toLowerCase(java.util.Locale.ROOT).replace('_', '-')))));
                    return named(new ItemStack(Material.RED_STAINED_GLASS_PANE),
                            text("workbench.bench.status-blocked", BAD, "recipe", recipe.name()), lore);
                }
                return named(new ItemStack(Material.CLOCK), text("workbench.bench.status-ready", OK, "recipe", recipe.name()), lore);
            }
        }
    }

    /** 이 재료로 무엇이 나오는지 (무엇이 무엇이 되는지 안내). */
    private void addResult(List<Component> lore, Recipe recipe) {
        recipe.outputs().forEach((id, count) -> lore.add(text("workbench.bench.status-result", BODY, "item", displayName(id),
                "count", count)));
    }

    private Component missing(Holder holder, String id, int count) {
        var slots = holder.rules.slots();
        if (id.equals(holder.rules.coalItem())) {
            return text("workbench.bench.status-need-coal", HINT, "count", count);
        }
        if (slots.kind() == BenchSlots.Kind.ASSEMBLY && id.equals(holder.rules.bowlItem())) {
            return text("workbench.bench.status-need-bowl", HINT, "count", count);
        }
        return text("workbench.bench.status-need-item", HINT, "item", displayName(id), "count", count);
    }

    // ---- 아이템·문구 ----

    /** 문구 한 줄 (기울임 없음). 색은 화면 규칙이 정하고, 문구에 MiniMessage 색이 있으면 그 색이 우선한다. */
    private Component text(String key, TextColor color, Object... placeholders) {
        return messages.get(key, placeholders).colorIfAbsent(color).decoration(TextDecoration.ITALIC, false);
    }

    private static ItemStack named(ItemStack stack, Component name, List<Component> lore) {
        stack.editMeta(meta -> {
            meta.displayName(name);
            meta.lore(lore);
        });
        return stack;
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

    private static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    private static String format(double value) {
        return value == Math.floor(value) ? String.valueOf((long) value) : String.format("%.1f", value);
    }
}
