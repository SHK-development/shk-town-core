package kr.shkworld.shktown.listener;

import kr.shkworld.shktown.listener.equipment.EquipmentDesk;
import kr.shkworld.shktown.listener.equipment.EquipmentMenu;
import kr.shkworld.shktown.listener.equipment.GearBench;
import kr.shkworld.shktown.listener.equipment.LookMenu;
import kr.shkworld.shktown.listener.profile.ProfileMenu;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.InventoryView;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 우리 상자 메뉴가 열려 있을 때 온 안내를 창 제목 자리에 보여 준다 (개발자 요청 2026-12-23: 창이 열려 있으면 채팅을 읽을 수 없다).
 * 한 줄보다 긴 안내는 문장·낱말 단위로 나눠 차례로 보여 주고 끝나면 원래 제목으로 돌린다. 아이템은 건드리지 않는다.
 * 결과를 알리고 창을 다시 여는 메뉴가 많아, 보여 주는 동안 새로 열린 창에도 이어서 보인다. 장비 창들은 자기 제목 안내가 있어 뺀다.
 */
public final class MenuNotice implements Listener {
    /** 상자 창 제목에 들어가는 폭(픽셀). 창 176에서 양쪽 여백 8씩을 뺀 값보다 조금 좁다. */
    static final int TITLE_WIDTH = 158;
    private static final long PAGE_TICKS = 40;
    private static final int JOIN_TICKS = 10;
    /** 메뉴를 닫고 처리한 뒤 결과를 알리고 다시 여는 메뉴(선물함)를 기다리는 시간. */
    private static final int REOPEN_TICKS = 40;
    /** 클릭 한 번에 오는 신호들은 이 안에 온다. */
    private static final int CLICK_TICKS = 3;
    private static final String COLOR = "§x§2§F§4§F§9§4";

    private final JavaPlugin plugin;
    /** 메인 스레드에서만 쓴다. */
    private final Map<UUID, Showing> showing = new HashMap<>();
    /** 우리 메뉴를 마지막으로 닫은 틱. */
    private final Map<UUID, Integer> closed = new HashMap<>();
    private final Map<UUID, Waiting> waiting = new HashMap<>();

    /** 메뉴가 닫혀 있는 사이에 온 안내. {@code until} 틱까지 다시 열리면 보여 준다. */
    private record Waiting(Component message, int until) {
    }

    private static final class Showing {
        private final List<String> pages = new ArrayList<>();
        private int page;
        /** 마지막 안내가 온 틱. */
        private int lastTick;
        private InventoryView view;
        private String original;
        private String shown;
        private BukkitTask task;
    }

    public MenuNotice(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    /** {@code Messages.onSent}에 연결한다. 어느 스레드에서나 불린다. 안내 직후 창을 다시 여는 메뉴가 있어 다음 틱에 본다. */
    public void sent(UUID player, Component message) {
        if (plugin.isEnabled()) {
            plugin.getServer().getScheduler().runTask(plugin, () -> start(player, message));
        }
    }

    private void start(UUID id, Component message) {
        var player = plugin.getServer().getPlayer(id);
        var pages = pages(PlainTextComponentSerializer.plainText().serialize(message));
        if (player == null || pages.isEmpty()) {
            return;
        }
        if (!noticeable(player.getOpenInventory())) {
            int now = plugin.getServer().getCurrentTick();
            var closedAt = closed.get(id);
            if (closedAt != null && now - closedAt <= REOPEN_TICKS) {
                waiting.put(id, new Waiting(message, now + REOPEN_TICKS));
            }
            return;
        }
        var current = showing.computeIfAbsent(id, key -> new Showing());
        // 거의 동시에 온 안내는 한 동작의 결과라 이어 붙인다. 그 뒤에 온 것은 바로 새 안내로 바꾼다.
        int tick = plugin.getServer().getCurrentTick();
        boolean together = tick - current.lastTick <= JOIN_TICKS;
        current.lastTick = tick;
        if (!together) {
            current.pages.clear();
            current.page = 0;
        }
        if (!current.pages.containsAll(pages)) {
            current.pages.addAll(pages);
        }
        draw(player, current);
        if (current.task != null) {
            current.task.cancel();
        }
        current.task = plugin.getServer().getScheduler().runTaskTimer(plugin, () -> next(id), PAGE_TICKS, PAGE_TICKS);
    }

    private void next(UUID id) {
        var current = showing.get(id);
        var player = plugin.getServer().getPlayer(id);
        if (current == null || player == null) {
            stop(id);
            return;
        }
        if (++current.page < current.pages.size()) {
            draw(player, current);
            return;
        }
        restore(player, current);
        stop(id);
    }

    @SuppressWarnings("deprecation") // 열린 창의 제목을 바꾸는 Paper API는 문자열을 받는 이 메서드뿐이다.
    private static void draw(Player player, Showing current) {
        var view = player.getOpenInventory();
        if (!noticeable(view)) {
            return;
        }
        // 창이 바뀌었거나 메뉴가 스스로 제목을 바꿨으면 그 제목을 원래 제목으로 삼는다.
        if (view != current.view || !view.getTitle().equals(current.shown)) {
            current.view = view;
            current.original = view.getTitle();
        }
        view.setTitle(COLOR + current.pages.get(current.page));
        current.shown = view.getTitle();
    }

    @SuppressWarnings("deprecation")
    private static void restore(Player player, Showing current) {
        var view = player.getOpenInventory();
        if (view == current.view && view.getTitle().equals(current.shown)) {
            view.setTitle(current.original);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        var id = event.getPlayer().getUniqueId();
        var late = waiting.remove(id);
        if (late != null && plugin.getServer().getCurrentTick() <= late.until()) {
            sent(id, late.message());
        }
        if (showing.containsKey(id)) {
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                var current = showing.get(id);
                var player = plugin.getServer().getPlayer(id);
                if (current != null && player != null) {
                    draw(player, current);
                }
            });
        }
    }

    /**
     * 블록이나 NPC를 클릭했다. 창이 닫혀 있다는 뜻이므로 그전 안내는 이제 열릴 창에 보이지 않게 한다. 같은 클릭으로 방금 온 안내는 남긴다.
     */
    public void clicked(UUID id) {
        int now = plugin.getServer().getCurrentTick();
        closed.computeIfPresent(id, (key, tick) -> now - tick > CLICK_TICKS ? null : tick);
        waiting.computeIfPresent(id, (key, late) -> late.until() - REOPEN_TICKS < now - CLICK_TICKS ? null : late);
        var current = showing.get(id);
        if (current != null && now - current.lastTick > CLICK_TICKS) {
            stop(id);
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (noticeable(event.getView())) {
            closed.put(event.getPlayer().getUniqueId(), plugin.getServer().getCurrentTick());
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        var id = event.getPlayer().getUniqueId();
        stop(id);
        closed.remove(id);
        waiting.remove(id);
    }

    private void stop(UUID id) {
        var current = showing.remove(id);
        if (current != null && current.task != null) {
            current.task.cancel();
        }
    }

    /** 안내를 제목에 보여 주는 창을 보고 있는가. */
    public static boolean showsTo(Player player) {
        return noticeable(player.getOpenInventory());
    }

    private static boolean noticeable(InventoryView view) {
        var holder = view.getTopInventory().getHolder(false);
        return MenuClickSound.ownMenu(holder) && !EquipmentMenu.owns(holder) && !EquipmentDesk.owns(holder)
                && !LookMenu.owns(holder) && !GearBench.owns(holder) && !ProfileMenu.owns(holder);
    }

    /** 문장이 끝나는 곳에서 먼저 나누고, 한 문장이 한 줄을 넘으면 낱말 단위로 나눈다. 짧은 문장은 한 줄에 함께 둔다. */
    static List<String> pages(String text) {
        var result = new ArrayList<String>();
        for (var sentence : text.strip().split("(?<=[.!?])\\s+|\\R")) {
            if (sentence.isBlank()) {
                continue;
            }
            var last = result.isEmpty() ? "" : result.getLast() + " " + sentence.strip();
            if (!last.isEmpty() && width(last) <= TITLE_WIDTH) {
                result.set(result.size() - 1, last);
            } else {
                split(sentence.strip(), result);
            }
        }
        return result;
    }

    private static void split(String sentence, List<String> result) {
        var line = new StringBuilder();
        for (var word : sentence.split("\\s+")) {
            if (!line.isEmpty() && width(line + " " + word) > TITLE_WIDTH) {
                result.add(line.toString());
                line.setLength(0);
            }
            if (!line.isEmpty()) {
                line.append(' ');
            }
            for (int codePoint : word.codePoints().toArray()) {
                if (width(line + Character.toString(codePoint)) > TITLE_WIDTH) {
                    result.add(line.toString());
                    line.setLength(0);
                }
                line.appendCodePoint(codePoint);
            }
        }
        result.add(line.toString());
    }

    /** 기본 글꼴의 폭: 한글 9, 영문·숫자 6, 띄어쓰기 4픽셀. */
    static int width(String text) {
        return text.codePoints().map(codePoint -> codePoint == ' ' ? 4 : codePoint < 0x80 ? 6 : 9).sum();
    }
}
