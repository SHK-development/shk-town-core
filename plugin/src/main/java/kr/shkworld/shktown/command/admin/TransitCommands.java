package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.command.TransitCommand;
import kr.shkworld.shktown.config.transit.TransitSettings;
import kr.shkworld.shktown.core.transit.TaxiKind;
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
 *   <li>{@code reload <사유...>}: transit.yml(과 locations.yml)을 다시 읽는다.</li>
 *   <li>{@code list}: 읽은 정류장·노선을 보여 준다.</li>
 *   <li>{@code ride <bus> <출발 id> <도착 id> <사유...>}: 본인이 이용한다.</li>
 * </ul>
 */
public final class TransitCommands implements CommandExecutor, TabCompleter {
    private final JavaPlugin plugin;
    private final TransitSettings settings;
    private final TripService trips;
    private final Messages messages;
    private final kr.shkworld.shktown.service.audit.AdminAudit audit;

    /** @param trips 결제 확인을 쓸 수 없으면 null (ride는 쓸 수 없다고 알린다). */
    public TransitCommands(JavaPlugin plugin, TransitSettings settings, TripService trips, Messages messages,
                           kr.shkworld.shktown.service.audit.AdminAudit audit) {
        this.audit = audit;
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
            case "reload" -> reload(sender, args);
            case "list" -> list(sender);
            case "ride" -> ride(sender, args);
            default -> sender.sendMessage("/shktransit reload <사유...> | list | ride <bus> <출발 id> <도착 id> <사유...>");
        }
        return true;
    }

    private void reload(CommandSender sender, String[] args) {
        var request = audit.request(sender, "transit.reload", args, 1);
        if (request == null) {
            return;
        }
        boolean loaded = settings.reload();
        if (loaded) {
            audit.recordAsync(request.done(null, "transit.yml", "교통 설정 다시 읽기", null, null));
        }
        sender.sendMessage(loaded ? "transit.yml을 다시 읽었습니다 (경고는 콘솔 로그)."
                : "transit.yml을 읽지 못했습니다. 이전 설정을 그대로 씁니다 (콘솔 로그 확인).");
    }

    private void list(CommandSender sender) {
        var config = settings.get();
        sender.sendMessage("요금: 버스 " + config.busFare().map(String::valueOf).orElse("사용 불가") + ", 기차표 "
                + config.train().ticket().price());
        sender.sendMessage("기차: " + (config.train().open() ? "운행" : "운행 안 함(두 역의 지점을 모두 등록해야 합니다)") + ", 역 "
                + String.join(", ", config.train().ends().stream().map(end -> end.id() + "(" + end.name() + ")").toList())
                + ", " + config.train().intervalSeconds() + "초마다 출발");
        for (var route : config.network().routes()) {
            sender.sendMessage("버스 노선 " + route.id() + " (" + route.label() + ", " + route.island() + ", " + route.mode().name().toLowerCase(Locale.ROOT) + ", 요금 "
                    + route.fare().or(config::busFare).map(String::valueOf).orElse("사용 불가") + ", 이동 " + route.moveSeconds()
                    + "초, 정차 " + route.stopSeconds() + "초, 객실 "
                    + route.cabin().map(cabin -> cabin.spot().id()).orElse(route.scheduled() ? "미등록(탑승 불가)" : "없음(바로 이동)") + "): " + String.join(" > ", route.stops()));
        }
        for (var mode : List.of(TransitMode.TRAIN, TransitMode.TAXI, TransitMode.BUILDING)) {
            var stations = config.network().stations(mode);
            sender.sendMessage(mode.key() + " " + stations.size() + "곳: "
                    + String.join(", ", stations.stream().map(station -> station.id()).toList()));
        }
        var taxi = config.taxi();
        for (var kind : TaxiKind.values()) {
            var plan = taxi.plan(kind);
            sender.sendMessage((kind == TaxiKind.VIP ? "VIP 택시" : "일반 택시") + (taxi.open(kind) ? "" : " (부를 수 없음: 내부 칸"
                    + (kind == TaxiKind.VIP ? "과 도로 블록" : "") + "을 등록해야 함)") + ": 기본 " + plan.rates().baseFare() + "원 + 블록당 "
                    + plan.rates().perBlock() + "원, 칸 " + plan.cells().size() + "개, 재사용 대기 " + plan.cooldownSeconds() + "초, 이동 "
                    + plan.baseSeconds() + "초 + " + plan.blocksPerSecond() + "블록당 1초");
        }
        sender.sendMessage("택시 공통: 호출 대기 " + taxi.waitSeconds() + "초, 승차장 반경 " + taxi.standRadius() + "블록, VIP 도로 "
                + String.join(",", taxi.road().blocks()) + ", 섬 간 " + (taxi.interIsland() ? "가능" : "불가")
                + ", 목적지 분류 " + String.join(",", taxi.categories()) + " / 정류장 반경 " + config.boardRadius() + "블록");
    }

    private void ride(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "common.player-only");
            return;
        }
        var mode = args.length >= 4 ? TransitMode.of(args[1]).orElse(null) : null;
        if (mode == null) {
            sender.sendMessage("/shktransit ride <bus> <출발 id> <도착 id> <사유...>");
            return;
        }
        if (trips == null) {
            messages.send(sender, "transit.unavailable");
            return;
        }
        var request = audit.request(sender, "transit.ride", args, 4);
        if (request == null) {
            return;
        }
        // 위치 조건 없이 이용하는 시험이다: 요금·이동은 일반 이용과 같으므로 시작만 기록한다.
        audit.recordAsync(request.done(player.getUniqueId(), player.getName(),
                "교통 시험 이용 " + mode + " " + args[2] + " → " + args[3], null, null));
        trips.ride(player, mode, args[2], args[3], outcome -> player.sendMessage(TripMessages.of(messages, outcome)));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length >= 2 && args[0].equalsIgnoreCase("reload")) {
            return audit.completeReason("transit.reload", args, 1);
        }
        if (args.length >= 5 && args[0].equalsIgnoreCase("ride")) {
            return audit.completeReason("transit.ride", args, 4);
        }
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
