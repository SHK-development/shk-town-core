package kr.shkworld.shktown.listener.workbench;

import kr.shkworld.shktown.config.workbench.SceneSettings;
import kr.shkworld.shktown.core.workbench.CycleResult;
import kr.shkworld.shktown.core.workbench.Production;
import kr.shkworld.shktown.core.workbench.Recipe;
import kr.shkworld.shktown.core.workbench.RecipeFilter;
import kr.shkworld.shktown.core.workbench.StopReason;
import kr.shkworld.shktown.integration.glyphwork.OpenScreen;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.workbench.RecipeList;
import kr.shkworld.shktown.service.workbench.WorkbenchBoard;
import kr.shkworld.shktown.service.workbench.WorkbenchEngine;
import kr.shkworld.shktown.service.workbench.WorkbenchSession;
import kr.shkworld.shktown.core.workbench.WorkbenchStatus;
import kr.shkworld.shktown.service.workbench.WorkbenchView;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * 작업대의 Glyphwork 화면. 그림은 서버의 메뉴 파일이 그리고, 여기서는 보일 값({@link WorkbenchBoard})을 만들고 다시 그릴 때를 정한다.
 *
 * <p>Glyphwork는 화면이 닫힌 것을 알려 주지 않으므로 매 틱 지금 열린 화면을 본다. 작업대 화면이 아니면(ESC, 다른 화면, 상자 창)
 * 바로 세션을 닫아 생산을 멈추고 자리를 비운다. 한 회차의 차감과 지급은 엔진이 한 번에 끝내므로 언제 닫혀도 잃는 것이 없다.
 *
 * <p>조리대의 레시피 목록({@link #openList})도 같은 값으로 그린다. 이때는 세션을 닫지 않고 고른 것과 떠난 것을 조리대에 알린다.
 * 메인 스레드 전용 ({@link #value}만 아무 스레드).
 */
public final class WorkbenchScene implements WorkbenchView {
    /** 닫는 신호와 다시 그리는 신호가 엇갈려 화면이 남는 일을 막으려고, 닫힌 뒤 이만큼 지나 한 번 더 닫는다. */
    private static final long GHOST_TICKS = 5;
    /** 가방이 바뀌었는지 살피는 간격. */
    private static final long LOOK_TICKS = 10;
    /** 진행 막대의 칸 수. 막대가 한 칸도 움직이지 않으면 화면을 다시 보내지 않는다. */
    private static final int BAR_PIXELS = 216;

    private final JavaPlugin plugin;
    private final Messages messages;
    private final WorkbenchEngine engine;
    private final OpenScreen screens;
    private final Map<UUID, State> states = new HashMap<>();
    private final Map<UUID, WorkbenchBoard> boards = new ConcurrentHashMap<>();
    private SceneSettings settings;

    private static final class State {
        private final WorkbenchSession session;
        private final long deadline;
        /** 조리대에서 연 목록이면 고른 레시피를 받을 곳. 이 작업대의 생산 화면이면 null. */
        private final RecipeList.Picker picker;
        /** 목록 화면이 끝내 나타나지 않았을 때 할 일. */
        private final Runnable missing;
        /** 목록을 떠난다고 조리대에 알렸다. 조리대 창이 다시 열릴 때까지 화면을 살피지 않는다. */
        private boolean leaving;
        private RecipeFilter filter = RecipeFilter.ALL;
        private int page;
        private boolean shown;
        private boolean due;
        private long checkedAt;
        private long drawnAt;
        private int drawnBar;
        private Object seen;
        private CycleResult result;

        private State(WorkbenchSession session, long deadline, RecipeList.Picker picker, Runnable missing) {
            this.session = session;
            this.deadline = deadline;
            this.picker = picker;
            this.missing = missing;
        }
    }

    public WorkbenchScene(JavaPlugin plugin, Messages messages, WorkbenchEngine engine, OpenScreen screens,
                          SceneSettings settings) {
        this.plugin = plugin;
        this.messages = messages;
        this.engine = engine;
        this.screens = screens;
        this.settings = settings;
    }

    public void enable() {
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 1, 1);
    }

    /** 설정을 다시 읽었다. 메뉴 이름이 바뀌면 열려 있던 화면은 다음 틱에 닫힌다. */
    public void settings(SceneSettings next) {
        settings = next;
    }

    /** Glyphwork와 {@code /shkui}를 지금 쓸 수 있는가. */
    public boolean available() {
        var command = plugin.getServer().getPluginCommand("shkui");
        // 연결 전에는 Bukkit이 플러그인을 실행기로 돌려준다
        return plugin.getServer().getPluginManager().isPluginEnabled("Glyphwork") && command != null
                && command.getExecutor() != plugin;
    }

    @Override
    public void open(Player player, WorkbenchSession session) {
        open(player, session, null, null);
    }

    private void open(Player player, WorkbenchSession session, RecipeList.Picker picker, Runnable missing) {
        long now = plugin.getServer().getCurrentTick();
        var state = new State(session, now + settings.openWaitTicks(), picker, missing);
        states.put(player.getUniqueId(), state);
        look(player, state);
        plugin.getServer().dispatchCommand(plugin.getServer().getConsoleSender(),
                "shkui open " + menu(state) + " " + player.getName());
    }

    // ---------------------------------------------------------------- 조리대의 레시피 목록

    /** 조리대의 레시피 목록을 이 화면으로 열 수 있는가. */
    boolean listAvailable() {
        return !settings.listMenu().isEmpty() && available();
    }

    /** 조리대의 레시피 목록을 연다. 상자 창이 열려 있으면 Glyphwork가 그리지 않으므로 먼저 닫는다. */
    void openList(Player player, WorkbenchSession session, RecipeList.Picker picker, Runnable missing) {
        player.closeInventory();
        open(player, session, picker, missing);
    }

    boolean showingList(UUID playerId) {
        return list(playerId).isPresent();
    }

    /** 목록 화면을 닫고 잊는다. 조리대에는 알리지 않는다. */
    void leaveList(Player player) {
        list(player.getUniqueId()).ifPresent(state -> {
            close(player, StopReason.CLOSED);
            closeGhostLater(player);
        });
    }

    /**
     * 목록에서 레시피를 골랐다.
     *
     * @param all 만들 수 있는 만큼 모두 올리라는 뜻
     * @return 목록을 보고 있지 않으면 false
     */
    public boolean pick(Player player, String recipeId, boolean all) {
        var state = list(player.getUniqueId()).orElse(null);
        if (state == null) {
            return false;
        }
        state.session.recipes().stream().filter(recipe -> recipe.id().equalsIgnoreCase(recipeId)).findFirst().ifPresentOrElse(
                recipe -> state.picker.picked(player, recipe, all),
                () -> messages.send(player, "workbench.unknown-recipe", "recipe", recipeId));
        return true;
    }

    /** 목록에서 조리대로 돌아간다. @return 목록을 보고 있지 않으면 false */
    public boolean back(Player player) {
        var state = list(player.getUniqueId());
        state.ifPresent(list -> list.picker.back(player));
        return state.isPresent();
    }

    private Optional<State> list(UUID playerId) {
        return Optional.ofNullable(states.get(playerId)).filter(state -> state.picker != null);
    }

    @Override
    public void update(Player player, WorkbenchSession session, WorkbenchStatus status) {
        var state = states.get(player.getUniqueId());
        if (state != null && state.session == session && !seen(session, status).equals(state.seen)) {
            look(player, state); // 누른 단추에 이어 화면이 바로 다시 그려질 수 있어 값은 지금 맞춘다
            state.due = true;
        }
    }

    @Override
    public void finished(Player player, WorkbenchSession session, CycleResult result) {
        var state = states.get(player.getUniqueId());
        if (state != null) {
            state.result = result;
        }
    }

    @Override
    public void close(Player player, StopReason reason) {
        var state = states.get(player.getUniqueId());
        forget(player.getUniqueId());
        if (state != null && screens.showing(player, menu(state))) {
            screens.close(player);
        }
    }

    /** 목록 필터를 바꾸고 첫 쪽으로 간다. @return 이 화면을 쓰고 있지 않으면 false */
    public boolean filter(Player player, RecipeFilter filter) {
        return change(player, state -> {
            state.filter = filter;
            state.page = 0;
        });
    }

    /** 목록을 {@code by}쪽 넘긴다. @return 이 화면을 쓰고 있지 않으면 false */
    public boolean turn(Player player, int by) {
        return change(player, state -> state.page += by);
    }

    private boolean change(Player player, java.util.function.Consumer<State> change) {
        var state = states.get(player.getUniqueId());
        if (state == null) {
            return false;
        }
        change.accept(state);
        look(player, state);
        state.due = true;
        return true;
    }

    /** placeholder 값. 이 화면이 다루지 않는 키거나 화면을 쓰고 있지 않으면 비어 있다. 아무 스레드에서나 부를 수 있다. */
    public Optional<String> value(UUID playerId, String key) {
        return Optional.ofNullable(boards.get(playerId)).map(board -> board.value(key));
    }

    private void tick() {
        long now = plugin.getServer().getCurrentTick();
        for (var entry : List.copyOf(states.entrySet())) {
            var id = entry.getKey();
            var state = entry.getValue();
            var player = plugin.getServer().getPlayer(id);
            if (player == null || engine.session(id).orElse(null) != state.session) {
                forget(id);
                continue;
            }
            if (state.leaving) {
                continue;
            }
            if (!visible(player, state)) {
                if (state.shown || now >= state.deadline) {
                    left(player, state);
                }
                continue;
            }
            state.shown = true;
            if (now - state.checkedAt >= LOOK_TICKS) {
                var before = boards.get(id);
                look(player, state);
                state.due |= !boards.get(id).equals(before);
            }
            int bar = state.picker == null ? bar(state.session) : 0;
            state.due |= bar != state.drawnBar && now - state.drawnAt >= settings.redrawTicks();
            if (state.due) {
                state.due = false;
                state.drawnAt = now;
                state.drawnBar = bar;
                screens.redraw(player);
            }
        }
    }

    private static int bar(WorkbenchSession session) {
        return session.production().state() == Production.State.RUNNING ? (int) (session.status().progress() * BAR_PIXELS) : 0;
    }

    private String menu(State state) {
        return state.picker != null ? settings.listMenu() : settings.menu(state.session.profession().license().getId());
    }

    private boolean visible(Player player, State state) {
        return noInventory(player) && screens.showing(player, menu(state));
    }

    /** 상자 같은 창이 열려 있지 않다. */
    private static boolean noInventory(Player player) {
        var top = player.getOpenInventory().getType();
        return top == InventoryType.CRAFTING || top == InventoryType.CREATIVE;
    }

    /** 플레이어가 화면을 떠났거나 화면이 끝내 열리지 않았다. */
    private void left(Player player, State state) {
        if (state.picker != null) {
            leftList(player, state);
            return;
        }
        var id = player.getUniqueId();
        forget(id);
        if (!state.shown) {
            plugin.getLogger().warning("[작업대] " + menu(state) + " 화면이 열리지 않아 작업대를 닫습니다: player=" + id);
            messages.send(player, "workbench.unavailable");
        }
        engine.screenClosed(id);
        closeGhost(player);
        closeGhostLater(player);
    }

    /** 목록을 떠났다. ESC로 닫았으면 조리대로 돌아가고, 다른 화면으로 넘어갔으면 그 화면을 가리지 않게 조리대를 끝낸다. */
    private void leftList(Player player, State state) {
        if (state.shown && noInventory(player) && !screens.open(player)) {
            state.leaving = true;
            state.picker.back(player);
            return;
        }
        forget(player.getUniqueId());
        if (state.shown || !noInventory(player)) {
            state.picker.closed(player);
        } else {
            plugin.getLogger().warning("[작업대] " + menu(state) + " 화면이 열리지 않아 상자 화면으로 엽니다: player="
                    + player.getUniqueId());
            state.missing.run();
        }
    }

    private void closeGhostLater(Player player) {
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> closeGhost(player), GHOST_TICKS);
    }

    private void closeGhost(Player player) {
        if (player.isOnline() && !screens.open(player) && player.getOpenInventory().getType() == InventoryType.CRAFTING) {
            player.closeDialog();
        }
    }

    private void forget(UUID playerId) {
        states.remove(playerId);
        boards.remove(playerId);
    }

    /** 바뀌면 바로 다시 그려야 하는 것. 진행 시간은 뺀다. */
    private static Object seen(WorkbenchSession session, WorkbenchStatus status) {
        return List.of(status.state(), status.reason(), status.recipe(), status.produced(), status.failed(), session.quick(),
                session.protect(), session.grade());
    }

    // ---------------------------------------------------------------- 화면 값

    private void look(Player player, State state) {
        state.checkedAt = plugin.getServer().getCurrentTick();
        state.seen = seen(state.session, state.session.status());
        boards.put(player.getUniqueId(), board(player, state));
    }

    private WorkbenchBoard board(Player player, State state) {
        var session = state.session;
        // 조리대는 올려 둔 것만 쓰지만, 목록에서 고르면 가방의 재료를 올리므로 함께 센다
        var owned = state.picker == null ? engine.owned(player, session) : engine.ownedWithBag(player, session);
        var recipes = state.filter.apply(session.recipes(), session.quick().favorites(),
                recipe -> status(session, recipe, owned) == WorkbenchBoard.Status.OK, id -> owned.getOrDefault(id, 0));
        int pages = Math.max(1, (recipes.size() + WorkbenchBoard.ROWS - 1) / WorkbenchBoard.ROWS);
        state.page = Math.clamp(state.page, 0, pages - 1);
        var rows = recipes.stream().skip((long) state.page * WorkbenchBoard.ROWS).limit(WorkbenchBoard.ROWS)
                .map(recipe -> row(session, recipe, owned)).toList();
        var selected = session.production().recipe();
        var inputs = selected.map(recipe -> inputs(recipe, owned)).orElse(List.of());
        return new WorkbenchBoard(switch (state.filter) {
            case ALL -> "all";
            case FAVORITES -> "favorite";
            case CRAFTABLE -> "craftable";
        }, state.page + 1, pages, recipes.size(), rows,
                inputs, selected.map(recipe -> rewards(session, recipe)).orElse(List.of()),
                detail(player, state, selected.orElse(null), inputs));
    }

    /** 1회 생산에 드는 것 모두: 재료, 망치, 도면. */
    private static Map<String, Integer> needs(Recipe recipe) {
        var needs = new LinkedHashMap<>(recipe.inputs());
        recipe.hammer().ifPresent(hammer -> needs.merge(hammer.item(), 1, Integer::sum));
        recipe.blueprint().ifPresent(id -> needs.merge(id, 1, Integer::sum));
        return needs;
    }

    private static WorkbenchBoard.Status status(WorkbenchSession session, Recipe recipe, Map<String, Integer> owned) {
        if (!session.unlocked(recipe)) {
            return WorkbenchBoard.Status.LOCKED;
        }
        return needs(recipe).entrySet().stream().allMatch(need -> owned.getOrDefault(need.getKey(), 0) >= need.getValue())
                ? WorkbenchBoard.Status.OK : WorkbenchBoard.Status.SHORT;
    }

    private WorkbenchBoard.Row row(WorkbenchSession session, Recipe recipe, Map<String, Integer> owned) {
        var status = status(session, recipe, owned);
        var note = switch (status) {
            case OK -> text("workbench.screen.ok", "action", session.action(messages));
            case SHORT -> text("workbench.screen.short");
            case LOCKED -> locked(recipe);
        };
        return new WorkbenchBoard.Row(recipe.id(), WorkbenchBoard.icon(recipe.iconItem()),
                session.profession().title(recipe, engine.itemName(recipe.iconItem())), status, note, session.quick().favorite(recipe.id()));
    }

    private String locked(Recipe recipe) {
        return text("workbench.screen.locked", "grade",
                kr.shkworld.shktown.core.license.ProfessionalGrade.ofNumber(recipe.unlockRank()).label());
    }

    private List<WorkbenchBoard.Input> inputs(Recipe recipe, Map<String, Integer> owned) {
        var result = new ArrayList<WorkbenchBoard.Input>();
        needs(recipe).forEach((id, count) -> result.add(new WorkbenchBoard.Input(WorkbenchBoard.icon(id), engine.itemName(id),
                count, owned.getOrDefault(id, 0))));
        return result;
    }

    private List<WorkbenchBoard.Reward> rewards(WorkbenchSession session, Recipe recipe) {
        return WorkbenchMenu.outputs(session, recipe).stream().map(output -> new WorkbenchBoard.Reward(
                WorkbenchBoard.icon(output.item()), engine.itemName(output.item()), WorkbenchMenu.count(output),
                messages.showsChances() ? WorkbenchBoard.percent(output.rate()) : "")).toList();
    }

    private Map<String, String> detail(Player player, State state, Recipe recipe, List<WorkbenchBoard.Input> inputs) {
        var session = state.session;
        var detail = new HashMap<String, String>();
        detail.put("action", PlainTextComponentSerializer.plainText().serialize(session.action(messages)));
        detail.put("grade_name", text("workbench.menu.info", "profession", session.profession().name(),
                "grade", session.grade().label()));
        var output = recipe == null ? null : WorkbenchMenu.outputs(session, recipe).getFirst();
        detail.put("favorite", recipe != null && session.quick().favorite(recipe.id()) ? "yes" : "no");
        detail.put("output_icon", output == null ? "" : WorkbenchBoard.icon(output.item()));
        detail.put("output_count", output == null ? "" : WorkbenchMenu.count(output));
        detail.put("fee", recipe == null ? "" : String.format("%,d", recipe.fee()));
        var blueprint = engine.blueprintStatus(player, session);
        detail.put("blueprint_left", blueprint.map(status -> String.valueOf(status.next())).orElse(""));
        detail.put("protect", blueprint.isEmpty() ? "none" : session.protect() ? "on" : "off");
        detail.put("protect_held", blueprint.map(status -> String.valueOf(status.tickets())).orElse(""));
        detail.put("block", blocked(player, session, recipe, inputs));
        // 다른 레시피를 고르면 지난 결과를 지운다
        var result = session.production().lastSuccess().isPresent() ? state.result : null;
        detail.put("gained", result == null ? "" : items(result.gained()));
        detail.put("gained_1", result == null ? "" : items(result.gained(), 0, 2));
        detail.put("gained_2", result == null ? "" : items(result.gained(), 2, Integer.MAX_VALUE));
        detail.put("lost", result == null ? "" : items(result.lost()));
        // 한 줄에 두 종류까지만 들어간다. 이름이 긴 도면은 첫 줄에 혼자 둔다
        int first = result != null && recipe != null && recipe.blueprint().filter(result.lost()::containsKey).isPresent() ? 1 : 2;
        detail.put("lost_1", result == null ? "" : items(result.lost(), 0, first));
        detail.put("lost_2", result == null ? "" : items(result.lost(), first, Integer.MAX_VALUE));
        return detail;
    }

    /** 지금 시작할 수 없는 이유 한 줄. 시작할 수 있거나 생산 중이면 빈 글. */
    private String blocked(Player player, WorkbenchSession session, Recipe recipe, List<WorkbenchBoard.Input> inputs) {
        if (session.production().state() == Production.State.RUNNING) {
            return "";
        }
        if (recipe == null) {
            return text("workbench.menu.select-first");
        }
        if (!session.unlocked(recipe)) {
            return locked(recipe);
        }
        return engine.blockedReasons(player).stream().findFirst().map(reason -> switch (reason) {
            case NO_MATERIALS, NO_HAMMER, NO_BLUEPRINT -> lacking(inputs).orElseGet(() -> text(WorkbenchMenu.blockedText(reason)));
            default -> text(WorkbenchMenu.blockedText(reason));
        }).orElse("");
    }

    /** 모자란 재료 한 종류와 수, 더 있으면 몇 종류인지. 모두 있으면 빈 값. */
    private Optional<String> lacking(List<WorkbenchBoard.Input> inputs) {
        var lacking = inputs.stream().filter(input -> input.lacking() > 0).toList();
        if (lacking.isEmpty()) {
            return Optional.empty();
        }
        var first = lacking.getFirst();
        return Optional.of(lacking.size() == 1 ? text("workbench.screen.lack", "item", first.name(), "count", first.lacking())
                : text("workbench.screen.lack-more", "item", first.name(), "count", first.lacking(), "more", lacking.size() - 1));
    }

    private String items(Map<String, Integer> items) {
        return items(items, 0, Integer.MAX_VALUE);
    }

    private String items(Map<String, Integer> items, int skip, int limit) {
        return items.entrySet().stream().skip(skip).limit(limit)
                .map(entry -> text("workbench.result.item", "item", engine.itemName(entry.getKey()), "count", entry.getValue()))
                .collect(Collectors.joining(", "));
    }

    private String text(String key, Object... args) {
        return PlainTextComponentSerializer.plainText().serialize(messages.get(key, args));
    }
}
