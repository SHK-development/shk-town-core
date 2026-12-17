package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.command.TransitCommand;
import kr.shkworld.shktown.config.transit.TransitSettings;
import kr.shkworld.shktown.core.transit.TransitMode;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.transit.TripMessages;
import kr.shkworld.shktown.service.transit.TripService;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 교통 운영·시험 명령 (관리자 전용, shktown.transit.admin). 플레이어가 쓰는 흐름은 {@link TransitCommand}(/교통)이고,
 * {@code ride}는 위치 조건 없이 {@link TripService#ride}를 시험하기 위한 것이다. 요금이 실제로 빠지고 이동한다.
 * <ul>
 *   <li>{@code reload}: transit.yml(과 locations.yml)을 다시 읽는다.</li>
 *   <li>{@code list}: 읽은 정류장·노선을 보여 준다.</li>
 *   <li>{@code ride <bus|train> <출발 id> <도착 id>}: 본인이 이용한다.</li>
 * </ul>
 */
public final class TransitCommands implements CommandExecutor, TabCompleter {
    private final JavaPlugin plugin;
    private final TransitSettings settings;
    private final TripService trips;
    private final Messages messages;

    /** @param trips 결제 확인을 쓸 수 없으면 null (ride는 쓸 수 없다고 알린다). */
    public TransitCommands(JavaPlugin plugin, TransitSettings settings, TripService trips, Messages messages) {
        this.plugin = plugin;
        this.settings = settings;
        this.trips = trips;
        this.messages = messages;
    }

    public void enable() {
        var command = Objects.requireNonNull(plugin.getCommand("shktransit"));
        command.setExecutor(this);
        command.setTabCompleter(this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        var sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "reload" -> sender.sendMessage(settings.reload() ? "transit.yml을 다시 읽었습니다 (경고는 콘솔 로그)."
                    : "transit.yml을 읽지 못했습니다. 이전 설정을 그대로 씁니다 (콘솔 로그 확인).");
            case "list" -> list(sender);
            case "ride" -> ride(sender, args);
            default -> sender.sendMessage("/shktransit reload | list | ride <bus|train> <출발 id> <도착 id>");
        }
        return true;
    }

    private void list(CommandSender sender) {
        var config = settings.get();
        sender.sendMessage("요금: 버스 " + config.busFare().map(String::valueOf).orElse("사용 불가") + ", 기차 "
                + config.trainFare().map(String::valueOf).orElse("사용 불가"));
        for (var route : config.network().routes()) {
            sender.sendMessage("버스 노선 " + route.id() + " (" + route.name() + "): " + String.join(" > ", route.stops()));
        }
        for (var mode : List.of(TransitMode.TRAIN, TransitMode.TAXI)) {
            var stations = config.network().stations(mode);
            sender.sendMessage(mode.key() + " " + stations.size() + "곳: "
                    + String.join(", ", stations.stream().map(station -> station.id()).toList()));
        }
        var ride = config.taxiRide();
        sender.sendMessage("택시 [임시]: 대기 " + ride.waitSeconds() + "초, 허용 이동 " + ride.moveTolerance() + "블록, 피해 취소 "
                + ride.cancelOnDamage() + ", 목적지 분류 " + String.join(",", ride.categories()) + " / 이용 반경 "
                + config.boardRadius() + "블록, 메뉴 " + (config.menu().isEmpty() ? "(없음)" : config.menu()));
    }

    private void ride(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(messages.get("common.player-only"));
            return;
        }
        var mode = args.length == 4 ? TransitMode.of(args[1]).orElse(null) : null;
        if (mode == null) {
            sender.sendMessage("/shktransit ride <bus|train> <출발 id> <도착 id>");
            return;
        }
        if (trips == null) {
            sender.sendMessage(messages.get("transit.unavailable"));
            return;
        }
        trips.ride(player, mode, args[2], args[3], outcome -> player.sendMessage(TripMessages.of(messages, outcome)));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        var prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        var candidates = switch (args.length) {
            case 1 -> List.of("reload", "list", "ride");
            case 2 -> args[0].equalsIgnoreCase("ride") ? List.of("bus", "train") : List.<String>of();
            case 3, 4 -> args[0].equalsIgnoreCase("ride") && TransitMode.of(args[1]).isPresent()
                    ? settings.get().network().stations(TransitMode.of(args[1]).get()).stream().map(s -> s.id()).toList()
                    : List.<String>of();
            default -> List.<String>of();
        };
        return candidates.stream().filter(candidate -> candidate.startsWith(prefix)).toList();
    }
}
