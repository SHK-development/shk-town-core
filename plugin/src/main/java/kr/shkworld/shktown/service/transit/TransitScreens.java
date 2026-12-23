package kr.shkworld.shktown.service.transit;

import kr.shkworld.shktown.core.transit.Station;
import kr.shkworld.shktown.core.transit.TaxiKind;
import kr.shkworld.shktown.core.transit.TransitOptions;
import kr.shkworld.shktown.message.Messages;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.function.Predicate;

/**
 * 지금 상황에 맞는 교통 화면을 연다: 버스에 타고 있으면 객실, 순환 버스 정류장이거나 버스를 예약했으면 도착 안내, 바로 이동하는 버스 정류장이면 목적지 선택
 * (transit.yml {@code menu}). 휴대폰에서 택시 종류를 고르면 약도(없으면 목적지 목록)를 연다. 화면이 없으면 같은 내용을 글로 보여 준다. 우클릭과 명령이 함께 쓴다.
 */
public final class TransitScreens {
    private static final int LIST_LIMIT = 20;

    private final JavaPlugin plugin;
    private final TransitUse use;
    private final TaxiDesk taxi;
    private final Messages messages;
    private final Predicate<Player> taxiMap;

    /** @param taxiMap 택시 약도를 연다. 열 수 없으면 false이고 목록 화면을 대신 연다 */
    public TransitScreens(JavaPlugin plugin, TransitUse use, TaxiDesk taxi, Messages messages, Predicate<Player> taxiMap) {
        this.plugin = plugin;
        this.use = use;
        this.taxi = taxi;
        this.messages = messages;
        this.taxiMap = taxiMap;
    }

    public void open(Player player) {
        taxi.forget(player);
        var current = use.config();
        if (use.buses().riding(player)) {
            if (!openMenu(player, current.menus().bus())) {
                messages.send(player, "transit-use.bus.help");
            }
            return;
        }
        if (use.busWait(player).isPresent()) {
            if (!openMenu(player, current.menus().busStop())) {
                messages.send(player, "transit-use.bus.cancel-command");
            }
            return;
        }
        if (use.train(player).isPresent()) {
            if (!openMenu(player, current.train().cancelMenu())) {
                messages.send(player, "transit-use.train.cancel-command");
            }
            return;
        }
        var call = taxi.view(player).call();
        if (call.isPresent()) {
            messages.send(player, call.get().riding() ? "transit-use.taxi.state.riding" : "transit-use.taxi.state.reserved");
            return;
        }
        var here = use.here(player);
        if (here.isEmpty()) {
            messages.send(player, "transit-use.not-here");
            return;
        }
        var menu = TransitUse.scheduledStop(current, here.get().station()) ? current.menus().busStop() : current.menus().choose();
        if (!openMenu(player, menu)) {
            list(player);
        }
    }

    /** 휴대폰에서 부를 택시 종류를 골랐다. 지금 부를 수 있으면 목적지 화면을 연다. */
    public void taxi(Player player, TaxiKind kind) {
        if (taxi.choose(player, kind) && !taxiMap.test(player) && !openMenu(player, use.config().menus().taxi())) {
            list(player);
        }
    }

    private boolean openMenu(Player player, String menu) {
        return openMenu(plugin, player, menu);
    }

    /** @return 메뉴 이름이 비었거나 UI가 없어 열지 못하면 false */
    static boolean openMenu(JavaPlugin plugin, Player player, String menu) {
        var ui = plugin.getServer().getPluginCommand("shkui");
        if (menu.isEmpty() || ui == null || ui.getExecutor() == plugin) { // 연결 전에는 Bukkit이 플러그인을 실행기로 돌려준다
            return false;
        }
        plugin.getServer().dispatchCommand(plugin.getServer().getConsoleSender(), "shkui open " + menu + " " + player.getName());
        return true;
    }

    /** 갈 수 있는 곳과 다음 버스를 글로 보여 준다. 택시 종류를 골랐으면 택시로 갈 수 있는 곳이다. */
    public void list(Player player) {
        var choice = taxi.choice(player);
        if (choice.isPresent()) {
            options(player, choice.get().from(), choice.get().view().options());
            return;
        }
        var view = use.view(player);
        if (view.here().isEmpty()) {
            messages.send(player, "transit-use.not-here");
            return;
        }
        var station = view.here().get().station();
        for (var arrival : view.arrivals()) {
            player.sendMessage(messages.get(arrival.here() ? "transit-use.bus.board-here" : "transit-use.bus.board-coming",
                    "line", arrival.route().label(), "seconds", String.valueOf(arrival.seconds())));
            messages.send(player, "transit-use.bus.board-command", "id", arrival.route().id());
        }
        if (TransitUse.scheduledStop(use.config(), station)) {
            return;
        }
        options(player, station, view.options());
    }

    private void options(Player player, Station from, List<TransitOptions.Option> options) {
        messages.send(player, "transit-use.list-header", "station", from.name(), "count", String.valueOf(options.size()));
        for (var option : options.subList(0, Math.min(LIST_LIMIT, options.size()))) {
            player.sendMessage(option.fare().isPresent()
                    ? messages.get("transit-use.list-line", "id", option.station().id(), "name", option.station().name(),
                            "fare", String.format("%,d", option.fare().getAsLong()))
                    : messages.get("transit-use.list-line-undecided", "id", option.station().id(), "name", option.station().name()));
        }
        if (options.size() > LIST_LIMIT) {
            messages.send(player, "transit-use.list-more", "count", String.valueOf(options.size() - LIST_LIMIT));
        }
    }
}
