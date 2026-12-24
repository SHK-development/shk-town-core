package kr.shkworld.shktown.listener;

import kr.shkworld.shktown.listener.equipment.EquipmentDesk;
import kr.shkworld.shktown.listener.equipment.EquipmentMenu;
import kr.shkworld.shktown.listener.equipment.GearBench;
import kr.shkworld.shktown.listener.equipment.LookMenu;
import kr.shkworld.shktown.listener.profile.ProfileMenu;
import kr.shkworld.shktown.listener.repair.RepairStation;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.format.TextColor;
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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 우리 상자 메뉴가 열려 있을 때 온 안내를 창 제목 자리에 보여 준다 (개발자 요청 2026-12-23: 창이 열려 있으면 채팅을 읽을 수 없다).
 * 한 줄보다 긴 안내는 문장·낱말 단위로 나눠 차례로 보여 주고 끝나면 원래 제목으로 돌린다. 아이템은 건드리지 않는다.
 * 결과를 알리고 창을 다시 여는 메뉴가 많아, 보여 주는 동안 새로 열린 창에도 이어서 보인다. 다 넘기기 전에 창을 닫아 못 본 안내는 채팅에
 * 한 번 남긴다. 장비 창들은 자기 제목 안내가 있어 뺀다. 제목에 든 배경 그림은 그대로 두고 글만 바꾼다.
 * 아이템을 옮기지 못하게 막은 이유({@link #refused})는 상자나 거래 창처럼 우리 메뉴가 아닌 창에도 보인다.
 */
public final class MenuNotice implements Listener {
    /** 상자 창 제목에 들어가는 폭(픽셀). 창 176에서 양쪽 여백 8씩을 뺀 값보다 조금 좁다. */
    static final int TITLE_WIDTH = 158;
    private static final long PAGE_TICKS = 40;
    /** 창이 결과를 먼저 보여 주고 있을 때 ({@link NoticeTitle}) 다시 물어보는 간격. */
    private static final long RETRY_TICKS = 5;
    /** 제목에 넣은 CraftEngine 그림 글자. 글자를 칠 자리로 돌아가는 마지막 shift까지가 그림이다. */
    private static final Pattern PICTURE = Pattern.compile("^.*<image:.*<shift:-?\\d+>");
    /** 거의 동시에 온 안내로 보는 간격. 연달아 누른 단추의 결과까지 이어 붙이면 앞의 결과가 남아 보인다. */
    private static final int JOIN_TICKS = 3;
    /** 메뉴를 닫고 처리한 뒤 결과를 알리고 다시 여는 메뉴(선물함)를 기다리는 시간. */
    private static final int REOPEN_TICKS = 40;
    /** 클릭 한 번에 오는 신호들은 이 안에 온다. */
    private static final int CLICK_TICKS = 3;
    /** 안내 글의 색. */
    public static final TextColor TEXT_COLOR = TextColor.color(0x2F4F94);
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
        /** 지금 쪽이 창에 보인 적이 있다. 결과가 먼저 보이는 동안에는 false다. */
        private boolean drawn;
        /** 마지막 안내가 온 틱. */
        private int lastTick;
        private InventoryView view;
        private String original;
        private String shown;
        private BukkitTask task;
        /** 우리 메뉴가 아닌 창에도 보인다. */
        private boolean anywhere;
        /** 안내마다 나뉜 쪽. */
        private final Map<Component, List<String>> notices = new HashMap<>();
        private final Set<String> seen = new HashSet<>();
        /** 채팅에 보내지 않고 이 창이 맡은 안내 ({@link #shows}). */
        private final Set<Component> onlyHere = new HashSet<>();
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

    /** {@code Messages.onRefused}에 연결한다. 클릭 이벤트 안에서 불리므로 창은 다음 틱에 만진다. */
    public void refused(Player player, Component message) {
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (player.isOnline() && (noticeable(player.getOpenInventory()) || plain(player.getOpenInventory()))) {
                begin(player, pages(PlainTextComponentSerializer.plainText().serialize(message)), true);
            }
        });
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
        begin(player, pages, false);
        showing.get(id).notices.put(message, pages);
    }

    private void begin(Player player, List<String> pages, boolean anywhere) {
        var id = player.getUniqueId();
        var current = showing.computeIfAbsent(id, key -> new Showing());
        current.anywhere = anywhere;
        if (current.view != player.getOpenInventory()) {
            current.view = null;
        }
        // 거의 동시에 온 안내는 한 동작의 결과라 이어 붙인다. 그 뒤에 온 것은 바로 새 안내로 바꾼다.
        int tick = plugin.getServer().getCurrentTick();
        // 결과에 밀려 아직 보이지 않은 안내도 지우지 않고 뒤에 붙인다.
        boolean together = !current.drawn || tick - current.lastTick <= JOIN_TICKS;
        current.lastTick = tick;
        if (!together) {
            current.pages.clear();
            current.page = 0;
            current.notices.clear();
            current.seen.clear();
            current.onlyHere.clear();
        }
        if (!current.pages.containsAll(pages)) {
            current.pages.addAll(pages);
        }
        draw(player, current);
        later(id, current);
    }

    private void later(UUID id, Showing current) {
        if (current.task != null) {
            current.task.cancel();
        }
        current.task = plugin.getServer().getScheduler().runTaskLater(plugin, () -> next(id),
                current.drawn ? PAGE_TICKS : RETRY_TICKS);
    }

    private void next(UUID id) {
        var current = showing.get(id);
        var player = plugin.getServer().getPlayer(id);
        if (current == null || player == null) {
            stop(id);
            return;
        }
        if (!drawable(player.getOpenInventory(), current)) {
            later(id, current); // 창을 닫았다. 곧 다시 열리지 않으면 onClose가 정리한다
            return;
        }
        if (!current.drawn || covered(player, current)) {
            draw(player, current);
            later(id, current);
            return;
        }
        if (++current.page < current.pages.size()) {
            draw(player, current);
            later(id, current);
            return;
        }
        restore(player, current);
        stop(id);
    }

    /** 보여 주던 쪽이 그사이 나온 결과에 가려졌는가. */
    private static boolean covered(Player player, Showing current) {
        return player.getOpenInventory().getTopInventory().getHolder(false) instanceof NoticeTitle title
                && !title.notice(player, current.pages.get(current.page));
    }

    @SuppressWarnings("deprecation") // 열린 창의 제목을 바꾸는 Paper API는 문자열을 받는 이 메서드뿐이다.
    private static void draw(Player player, Showing current) {
        var view = player.getOpenInventory();
        if (!drawable(view, current)) {
            return;
        }
        var page = current.pages.get(current.page);
        if (view.getTopInventory().getHolder(false) instanceof NoticeTitle title) {
            current.view = view;
            current.drawn = title.notice(player, page);
            if (current.drawn) {
                current.seen.add(page);
            } else {
                current.seen.remove(page);
            }
            return;
        }
        // 창이 바뀌었거나 메뉴가 스스로 제목을 바꿨으면 그 제목을 원래 제목으로 삼는다.
        if (view != current.view || !view.getTitle().equals(current.shown)) {
            current.view = view;
            var title = koreanTitle(view);
            current.original = title == null ? view.getTitle() : title;
        }
        view.setTitle(picture(current.original) + COLOR + page);
        current.shown = view.getTitle();
        current.drawn = true;
        current.seen.add(page);
    }

    /** 제목에서 글 앞의 배경 그림 부분. 그림이 없으면 빈 문자열이다. */
    static String picture(String title) {
        var matcher = PICTURE.matcher(title);
        return matcher.find() ? matcher.group() : "";
    }

    private static boolean drawable(InventoryView view, Showing current) {
        return noticeable(view) || current.anywhere && (view == current.view || current.view == null && plain(view));
    }

    /** 창을 닫아 끝까지 보지 못한 안내를 채팅에 남기고 끝낸다. */
    private void finish(Player player, Showing current) {
        current.onlyHere.stream().filter(message -> !current.seen.containsAll(current.notices.get(message)))
                .forEach(player::sendMessage);
        stop(player.getUniqueId());
    }

    @SuppressWarnings("deprecation")
    private static void restore(Player player, Showing current) {
        var view = player.getOpenInventory();
        if (view.getTopInventory().getHolder(false) instanceof NoticeTitle title) {
            title.notice(player, null);
        } else if (view == current.view && view.getTitle().equals(current.shown)) {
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
                    boolean waited = !current.drawn;
                    draw(player, current);
                    if (waited && current.drawn) {
                        later(id, current); // 짧게 다시 묻던 타이머를 한 쪽을 보여 주는 시간으로 바꾼다
                    }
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
        var player = plugin.getServer().getPlayer(id);
        if (current != null && player != null && now - current.lastTick > CLICK_TICKS) {
            finish(player, current);
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (noticeable(event.getView())) {
            closed.put(event.getPlayer().getUniqueId(), plugin.getServer().getCurrentTick());
        }
        var current = showing.get(event.getPlayer().getUniqueId());
        if (current != null && event.getPlayer() instanceof Player player && plugin.isEnabled()) {
            plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
                if (player.isOnline() && showing.get(player.getUniqueId()) == current
                        && !drawable(player.getOpenInventory(), current)) {
                    finish(player, current);
                }
            }, REOPEN_TICKS);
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

    /** 우리 창을 보고 있거나, 결과를 알린 뒤 다시 열 창을 방금 닫았는가. 메인 스레드. */
    boolean near(Player player) {
        var closedAt = closed.get(player.getUniqueId());
        var holder = player.getOpenInventory().getTopInventory().getHolder(false);
        return noticeable(player.getOpenInventory()) || holder instanceof OwnNotice
                || closedAt != null && plugin.getServer().getCurrentTick() - closedAt <= REOPEN_TICKS;
    }

    /** {@code sentAt} 틱에 보낸 안내가 보고 있는 창에 보이는가. 그렇다면 다 보여 주기 전에 창이 닫혔을 때 채팅에 남기는 일도 맡는다. */
    boolean shows(Player player, Component message, int sentAt) {
        var view = player.getOpenInventory();
        if (!noticeable(view)) {
            return view.getTopInventory().getHolder(false) instanceof OwnNotice own && own.noticedAt() >= sentAt;
        }
        var current = showing.get(player.getUniqueId());
        if (current == null || !current.notices.containsKey(message)) {
            return false;
        }
        current.onlyHere.add(message);
        return true;
    }

    private static boolean noticeable(InventoryView view) {
        var holder = view.getTopInventory().getHolder(false);
        return MenuClickSound.ownMenu(holder) && !EquipmentMenu.owns(holder) && !EquipmentDesk.owns(holder)
                && !LookMenu.owns(holder) && !GearBench.owns(holder) && !ProfileMenu.owns(holder)
                && !RepairStation.owns(holder);
    }

    /**
     * 우리 메뉴가 아니지만 제목을 잠시 바꿨다가 그대로 돌려놓을 수 있는 창인가. 그림 글꼴을 쓴 제목은 문자열로 되돌릴 수 없고,
     * 플레이어 가방 화면은 제목을 바꿀 수 없다.
     */
    private static boolean plain(InventoryView view) {
        return switch (view.getType()) {
            case CRAFTING, CREATIVE, PLAYER -> false;
            default -> view.getTopInventory().getType().isCreatable() && !usesFont(view.title()) && koreanTitle(view) != null;
        };
    }

    private static boolean usesFont(Component title) {
        return title.font() != null || title.children().stream().anyMatch(MenuNotice::usesFont);
    }

    /** 되돌릴 제목. 이름을 따로 붙이지 않은 상자의 제목은 번역 키라서, 문자열로 되돌리면 영어가 되므로 한국어 이름을 쓴다. 모르면 null. */
    @SuppressWarnings("deprecation")
    private static String koreanTitle(InventoryView view) {
        return view.title() instanceof TranslatableComponent title ? containerName(title.key()) : view.getTitle();
    }

    /** 바닐라 한국어 언어 파일의 이름. */
    static String containerName(String key) {
        return switch (key) {
            case "container.chest" -> "상자";
            case "container.chestDouble" -> "큰 상자";
            case "container.barrel" -> "통";
            case "container.enderchest" -> "엔더 상자";
            case "container.shulkerBox" -> "셜커 상자";
            case "container.hopper" -> "호퍼";
            case "container.dispenser" -> "발사기";
            case "container.dropper" -> "공급기";
            case "container.furnace" -> "화로";
            default -> null;
        };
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
