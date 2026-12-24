package kr.shkworld.shktown.service.workbench;

import kr.shkworld.shktown.config.workbench.ClickBoardSettings;
import kr.shkworld.shktown.config.workbench.WorkbenchConfig;
import kr.shkworld.shktown.core.license.ProfessionalGrade;
import kr.shkworld.shktown.core.workbench.BoardInput;
import kr.shkworld.shktown.core.workbench.CycleResult;
import kr.shkworld.shktown.core.workbench.Production;
import kr.shkworld.shktown.core.workbench.Recipe;
import kr.shkworld.shktown.core.workbench.StopReason;
import kr.shkworld.shktown.core.workbench.WorkbenchStatus;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.IntStream;

/**
 * 도마·믹싱볼(클릭 조리 작업대)의 우클릭 재료 투입 (COOK-REQ-010): 재료를 손에 들고 우클릭하면 조리대에 올리고, 좌클릭 N번째에
 * 한 회차를 판정한다. 판정·차감·경험치는 기존 {@link WorkbenchEngine#click}을 그대로 쓰고, 이 클래스는 재료를 올리는 일과
 * 레시피 확정, 취소(웅크리고 우클릭), 안내·표시만 맡는다. 메인 스레드에서만 쓴다.
 *
 * <ul>
 *   <li>빈손으로 우클릭하면 전체 레시피 목록({@link RecipeList})을 열고, 고른 레시피의 재료를 가방에서 한 번에 올린다.
 *   <li>올린 재료는 {@link SlotStock}(보이지 않는 인벤토리)에 보관한다. 엔진이 칸이 바뀔 때마다 DB에 기록하고, 세션이 끝나면
 *       (취소·퇴장·이동·사망·종료) 플레이어에게 돌려준다. 결과물은 플레이어 인벤토리로 간다.
 *   <li>올릴 때마다 {@link BoardInput}으로 만들 수 있는 레시피를 정해 엔진에 알린다. 클릭 횟수는 회차마다 0부터다.
 *   <li>조리대 위 글자({@link BoardDisplay})는 점검 주기마다 세션 상태에 맞춰 갱신하고, 세션이 없어지면 지운다.
 * </ul>
 */
public final class ClickCookingBoard {
    /** 열기 요청 뒤 이 틱 동안은 같은 조리대의 우클릭을 무시한다 (열리기 전 중복 요청과 거절 안내 도배 방지). 다른 조리대는 바로 쓸 수 있다. */
    private static final long OPEN_GRACE_TICKS = 40;
    /** 조리를 시작하지 못한 상태에서 좌클릭마다 다시 시도할 때의 최소 간격 (안내 도배 방지). */
    private static final long START_RETRY_TICKS = 20;
    private static final long SWEEP_TICKS = 10;

    /** 마지막 열기 요청: 조리대 위치와 우클릭을 무시할 마지막 틱. */
    private record OpenRequest(org.bukkit.Location bench, long until) {}

    private record Spot(String world, double x, double y, double z) {}

    private final JavaPlugin plugin;
    private final WorkbenchEngine engine;
    private ClickBoardSettings settings;
    private final Messages messages;
    private final RecipeList list;
    private final ResultText results;
    private final BoardDisplay display;
    private final BoardView view = new BoardView();
    private final Map<UUID, OpenRequest> opening = new HashMap<>();
    private final Map<UUID, Long> startTried = new HashMap<>();
    private final Set<UUID> guided = new HashSet<>();
    private List<Spot> spots = List.of();
    private BukkitTask sweeper;
    private long sweeps;

    public ClickCookingBoard(JavaPlugin plugin, WorkbenchEngine engine, ClickBoardSettings settings, Messages messages,
                             RecipeList list) {
        this.plugin = plugin;
        this.engine = engine;
        this.settings = settings;
        this.messages = messages;
        this.list = list;
        this.results = new ResultText(messages);
        this.display = new BoardDisplay(plugin, settings.displayHeight(), settings.itemHeight());
    }

    public void enable() {
        locate();
        sweeper = plugin.getServer().getScheduler().runTaskTimer(plugin, this::sweep, SWEEP_TICKS, SWEEP_TICKS);
    }

    /** workbench.yml을 다시 읽었다 (엔진의 작업대 설정을 바꾼 뒤에 부른다). 이미 올린 재료 칸은 그대로다. */
    public void reload(ClickBoardSettings next) {
        settings = next;
        display.heights(next.displayHeight(), next.itemHeight());
        locate();
    }

    /** 사용법을 알려 줄 조리대 위치를 엔진의 작업대 설정에서 다시 모은다. */
    public void locate() {
        var found = new ArrayList<Spot>();
        for (var placed : engine.config().stations().values()) {
            if (!placed.station().clickCooking()) {
                continue;
            }
            for (var key : placed.blocks()) {
                var parts = key.split(",");
                if (parts.length < 4) {
                    continue;
                }
                try {
                    int n = parts.length;
                    found.add(new Spot(String.join(",", java.util.Arrays.copyOfRange(parts, 0, n - 3)),
                            Integer.parseInt(parts[n - 3]) + 0.5, Integer.parseInt(parts[n - 2]) + 0.5,
                            Integer.parseInt(parts[n - 1]) + 0.5));
                } catch (NumberFormatException ignored) {
                    // 좌표가 아니면 엔진이 이 블록을 찾지도 못한다
                }
            }
        }
        spots = List.copyOf(found);
    }

    /** 플러그인을 끌 때: 점검을 멈추고 조리대 위 글자를 모두 지운다. 올린 재료는 엔진이 세션을 닫으며 돌려준다. */
    public void disable() {
        if (sweeper != null) {
            sweeper.cancel();
            sweeper = null;
        }
        display.clearAll();
        opening.clear();
        startTried.clear();
        guided.clear();
    }

    /** 접속 종료: 이 플레이어의 표시·안내 기록을 지운다. 올린 재료는 엔진이 돌려준다. */
    public void quit(UUID playerId) {
        display.clear(playerId);
        opening.remove(playerId);
        startTried.remove(playerId);
        guided.remove(playerId);
    }

    /** 이 블록이 클릭 조리 작업대(도마·믹싱볼)이면 그 정의. */
    public Optional<WorkbenchConfig.Placed> boardAt(Block block) {
        var key = WorkbenchConfig.blockKey(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
        return engine.config().at(key).filter(placed -> placed.station().clickCooking());
    }

    // ---------------------------------------------------------------- 우클릭: 올리기·취소

    /** 조리대를 우클릭했다: 웅크리고 있으면 올린 재료를 돌려받고, 빈손이면 레시피 목록을 열고, 아니면 손에 든 재료를 올린다. */
    public void rightClick(Player player, WorkbenchConfig.Placed placed, Block block) {
        var id = player.getUniqueId();
        if (guided.add(id)) {
            player.sendMessage(guideText(placed));
        }
        var center = block.getLocation().toCenterLocation();
        var session = boardSession(id, center);
        if (player.isSneaking()) {
            cancel(player, session);
            return;
        }
        if (session.isPresent()) {
            insert(player, session.get());
            return;
        }
        long now = plugin.getServer().getCurrentTick();
        var asked = opening.get(id);
        if (asked != null && asked.until() > now && asked.bench().equals(center)) {
            return;
        }
        opening.put(id, new OpenRequest(center, now + OPEN_GRACE_TICKS));
        engine.open(player, placed.station().id(), center, view);
    }

    private Optional<WorkbenchSession> boardSession(UUID playerId, org.bukkit.Location center) {
        return engine.session(playerId)
                .filter(s -> s.clickCooking() && s.stock() != null && s.anchor().getWorld().equals(center.getWorld())
                        && s.anchor().getBlockX() == center.getBlockX() && s.anchor().getBlockY() == center.getBlockY()
                        && s.anchor().getBlockZ() == center.getBlockZ());
    }

    /** 올린 재료를 모두 돌려받는다: 세션을 닫으면 엔진이 투입물을 플레이어에게 돌려준다 (넘치면 발밑에 떨어진다). */
    private void cancel(Player player, Optional<WorkbenchSession> session) {
        if (session.isEmpty() || session.get().stock().contents().isEmpty()) {
            player.sendActionBar(messages.get("workbench.board.cancel-empty"));
            session.ifPresent(s -> engine.close(player.getUniqueId(), StopReason.CLOSED, true));
            return;
        }
        engine.close(player.getUniqueId(), StopReason.CLOSED, true);
        messages.send(player, "workbench.board.cancelled");
    }

    /** 손에 든 재료를 올린다. 빈손이면 레시피 목록을 연다. 손에서 줄이는 것과 칸에 넣는 것은 같은 틱 안에서 끝난다. */
    private void insert(Player player, WorkbenchSession session) {
        var hand = player.getInventory().getItemInMainHand();
        var stock = session.stock();
        if (hand.isEmpty()) {
            list.openList(player, session, picker);
            refreshDisplay(player, session);
            return;
        }
        var name = hand.effectiveName();
        switch (BoardInput.check(session.recipes(), stock.owned().keySet(), CustomItems.id(hand))) {
            case NOT_INGREDIENT -> {
                player.sendActionBar(messages.get("workbench.board.not-ingredient", "item", name));
                return;
            }
            case NO_COMBINATION -> {
                player.sendActionBar(messages.get("workbench.board.no-combination", "item", name));
                return;
            }
            case ACCEPT -> { }
        }
        var moved = BoardTransfer.move(stock.inventory(), hand, settings.insertPerClick());
        if (moved.moved() == 0) {
            player.sendActionBar(messages.get("workbench.board.full"));
            return;
        }
        player.getInventory().setItemInMainHand(moved.rest());
        stock.changed();
        player.sendActionBar(messages.get("workbench.board.inserted", "item", name, "count", moved.moved()));
        report(player, session, sync(player, session, true));
        refreshDisplay(player, session);
    }

    /** 목록에서 고른 레시피의 재료를 올리고 목록을 닫는다. 조리는 조리대를 좌클릭해 이어 간다. */
    private final RecipeList.Picker picker = new RecipeList.Picker() {
        @Override
        public void picked(Player player, Recipe recipe, boolean all) {
            var session = engine.session(player.getUniqueId()).filter(s -> s.clickCooking() && s.stock() != null).orElse(null);
            if (session == null) {
                return;
            }
            if (!session.unlocked(recipe)) {
                engine.refuseLocked(player, recipe);
                return;
            }
            var stock = session.stock();
            var slots = IntStream.range(0, stock.inventory().getSize()).boxed().toList();
            if (!RecipeFill.fill(player, stock, recipe, id -> slots, all)) {
                messages.send(player, "workbench.fill-no-room");
                return;
            }
            stock.changed();
            list.close(player, StopReason.CLOSED);
            sync(player, session, true);
            var owned = stock.owned();
            if (!BoardInput.missing(recipe, owned).isEmpty()) {
                player.sendActionBar(messages.get("workbench.board.needs-more", "recipe", recipe.name(),
                        "missing", missingText(recipe, owned)));
            }
            refreshDisplay(player, session);
        }

        @Override
        public void back(Player player) {
            list.close(player, StopReason.CLOSED);
        }

        @Override
        public void closed(Player player) {
            // 올린 재료가 있으면 이어서 조리하고, 없으면 다음 점검이 자리를 비운다
        }
    };

    // ---------------------------------------------------------------- 레시피 확정·좌클릭

    /**
     * 올린 재료에 맞춰 엔진의 레시피·진행 상태를 맞춘다. 만들 수 있는 레시피가 확정되면 선택해 시작하고, 아니면 멈춘다.
     *
     * @param force false면 시작하지 못하는 상태(도구 없음 등)에서 {@link #START_RETRY_TICKS}마다 한 번만 다시 시도한다
     */
    BoardInput.Assessment sync(Player player, WorkbenchSession session, boolean force) {
        var assessment = BoardInput.assess(session.recipes(), session.stock().owned(), session::unlocked);
        var production = session.production();
        if (assessment instanceof BoardInput.Assessment.Ready ready) {
            boolean armed = production.state() == Production.State.RUNNING
                    && production.recipe().filter(r -> r.equals(ready.recipe())).isPresent();
            long now = plugin.getServer().getCurrentTick();
            if (!armed && (force || now - startTried.getOrDefault(player.getUniqueId(), -START_RETRY_TICKS) >= START_RETRY_TICKS)) {
                startTried.put(player.getUniqueId(), now);
                if (engine.select(player, ready.recipe().id())) {
                    engine.start(player);
                }
            }
        } else if (production.state() == Production.State.RUNNING) {
            engine.stop(player);
        }
        return assessment;
    }

    /** 조리를 시작할 수 없는 이유를 액션바로 알린다. 만들 수 있는 상태는 엔진이 시작·거절 안내를 한다. */
    private void report(Player player, WorkbenchSession session, BoardInput.Assessment assessment) {
        switch (assessment) {
            case BoardInput.Assessment.Ready ignored -> { }
            case BoardInput.Assessment.Empty ignored -> player.sendActionBar(messages.get("workbench.board.not-ready"));
            case BoardInput.Assessment.Locked locked -> player.sendActionBar(messages.get("workbench.recipe-locked",
                    "recipe", locked.recipe().name(), "grade", ProfessionalGrade.ofNumber(locked.recipe().unlockRank()).label()));
            case BoardInput.Assessment.NoRecipe ignored -> player.sendActionBar(messages.get("workbench.board.no-recipe"));
            case BoardInput.Assessment.NeedsMore more -> {
                var first = more.candidates().get(0);
                player.sendActionBar(messages.get("workbench.board.needs-more", "recipe", first.name(),
                        "missing", missingText(first, session.stock().owned())));
            }
        }
    }

    /** 조리대 좌클릭 직전: 올린 재료가 바뀐 채로 남아 있을 수 있으므로 레시피를 다시 맞춘다 (엔진의 클릭 처리 전). */
    public void beforeLeftClick(Player player, Block block) {
        boardSession(player.getUniqueId(), block.getLocation().toCenterLocation())
                .ifPresent(session -> sync(player, session, false));
    }

    /**
     * 조리대 좌클릭 직후: 엔진이 세었으면 표시만 갱신하고, 세지 못했으면 이유를 알린다.
     *
     * @param counted 엔진이 이 클릭을 처리했다
     */
    public void afterLeftClick(Player player, Block block, WorkbenchConfig.Placed placed, boolean counted) {
        var session = boardSession(player.getUniqueId(), block.getLocation().toCenterLocation());
        if (session.isEmpty()) {
            if (engine.full(placed, block.getLocation())) {
                player.sendActionBar(messages.get("workbench.station-busy", "station", placed.station().name()));
            } else if (!counted) {
                player.sendActionBar(messages.get("workbench.board.not-ready"));
            }
            return;
        }
        if (!counted) {
            report(player, session.get(), BoardInput.assess(session.get().recipes(), session.get().stock().owned(),
                    session.get()::unlocked));
        }
        refreshDisplay(player, session.get());
    }

    // ---------------------------------------------------------------- 안내·표시

    private Component guideText(WorkbenchConfig.Placed placed) {
        return messages.get("workbench.board.guide", "station", placed.station().name(),
                "clicks", placed.station().activeClicks());
    }

    private String missingText(Recipe recipe, Map<String, Integer> owned) {
        var text = new StringBuilder();
        BoardInput.missing(recipe, owned).forEach((id, lack) -> text.append(text.isEmpty() ? "" : ", ")
                .append(itemName(id)).append(' ').append(lack).append('개'));
        return text.toString();
    }

    private static String itemName(String id) {
        try {
            return PlainTextComponentSerializer.plainText().serialize(CustomItems.create(id, 1).effectiveName());
        } catch (RuntimeException e) {
            return id;
        }
    }

    /** 조리대 위 글자: 조리대 이름, 올린 재료, 조리 상태 (임시, UI/UX 시안 대기). */
    private Component displayText(WorkbenchSession session) {
        var lines = new ArrayList<Component>();
        lines.add(messages.get("workbench.board.display.title", "station", session.placed().station().name()));
        var owned = new TreeMap<>(session.stock().owned());
        if (owned.isEmpty()) {
            lines.add(messages.get("workbench.board.display.empty"));
        }
        owned.forEach((id, count) -> lines.add(messages.get("workbench.board.display.line", "item", itemName(id), "count", count)));
        var production = session.production();
        if (session.result().isPresent()) {
            lines.add(results.full(session, session.result().get()));
        } else if (production.state() == Production.State.RUNNING && production.recipe().isPresent()) {
            lines.add(messages.get("workbench.board.display.progress", "recipe", production.recipe().get().name(),
                    "count", session.clicks().count(), "clicks", session.clicks().required()));
        } else if (!owned.isEmpty()) {
            lines.add(messages.get("workbench.board.display.idle"));
        }
        return Component.join(JoinConfiguration.newlines(), lines);
    }

    private void refreshDisplay(Player player, WorkbenchSession session) {
        display.show(player, session, displayText(session), models(session));
    }

    /** 올린 재료의 종류마다 1개짜리 묶음. */
    private static List<ItemStack> models(WorkbenchSession session) {
        var byId = new TreeMap<String, ItemStack>();
        session.stock().contents().forEach(stack -> byId.putIfAbsent(CustomItems.id(stack), stack));
        byId.values().forEach(stack -> stack.setAmount(1));
        return List.copyOf(byId.values());
    }

    /** 점검: 세션이 있는 플레이어는 글자를 맞추고, 없는 플레이어는 지운다. 올린 재료가 없으면
     * 다음 사람이 쓸 수 있게 자리를 비운다 (1대당 1명). 처음 다가온 플레이어에게는 사용법을 알린다. */
    private void sweep() {
        sweeps++;
        boolean guideDue = sweeps % 2 == 0;
        for (var player : plugin.getServer().getOnlinePlayers()) {
            var id = player.getUniqueId();
            var session = engine.session(id).filter(s -> s.clickCooking() && s.stock() != null);
            if (session.isPresent() && session.get().stock().contents().isEmpty() && session.get().result().isEmpty()
                    && !list.showingList(id)) {
                engine.close(id, StopReason.CLOSED, true);
            } else if (session.isPresent()) {
                refreshDisplay(player, session.get());
            } else {
                display.clear(id);
                if (guideDue && !guided.contains(id)) {
                    nearBoard(player).ifPresent(placed -> {
                        guided.add(id);
                        player.sendMessage(guideText(placed));
                    });
                }
            }
        }
    }

    private Optional<WorkbenchConfig.Placed> nearBoard(Player player) {
        var location = player.getLocation();
        double limit = settings.guideDistance() * settings.guideDistance();
        for (var spot : spots) {
            if (spot.world().equals(location.getWorld().getName()) && location.distanceSquared(
                    new org.bukkit.Location(location.getWorld(), spot.x(), spot.y(), spot.z())) <= limit) {
                return engine.config().at(WorkbenchConfig.blockKey(spot.world(), (int) Math.floor(spot.x()),
                        (int) Math.floor(spot.y()), (int) Math.floor(spot.z()))).filter(p -> p.station().clickCooking());
            }
        }
        return Optional.empty();
    }

    // ---------------------------------------------------------------- 화면 연결

    /** 화면이 없는 작업대 화면: 세션이 열리면 투입물을 연결하고 손에 든 재료를 올린다. */
    private final class BoardView implements WorkbenchView {
        @Override
        public void open(Player player, WorkbenchSession session) {
            opening.remove(player.getUniqueId());
            int slots = settings.inputSlots();
            var stock = new SlotStock(Bukkit.createInventory(null, slots), IntStream.range(0, slots).toArray(), new int[0],
                    new PlayerStock(player));
            if (!engine.attachStock(player, stock)) {
                engine.close(player.getUniqueId(), StopReason.CLOSED, false);
                messages.send(player, "workbench.board.retry");
                return;
            }
            insert(player, session);
        }

        @Override
        public void update(Player player, WorkbenchSession session, WorkbenchStatus status) {
            if (session.stock() != null && engine.session(player.getUniqueId()).filter(s -> s == session).isPresent()) {
                refreshDisplay(player, session);
                list.update(player, session, status);
            }
        }

        @Override
        public void finished(Player player, WorkbenchSession session, CycleResult result) {
            player.sendMessage(results.full(session, result));
        }

        @Override
        public void close(Player player, StopReason reason) {
            list.close(player, reason);
            display.clear(player.getUniqueId());
        }
    }
}
