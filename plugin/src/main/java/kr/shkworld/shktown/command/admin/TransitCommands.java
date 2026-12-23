package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.command.TransitCommand;
import kr.shkworld.shktown.config.transit.TransitSettings;
import kr.shkworld.shktown.core.transit.TaxiKind;
import kr.shkworld.shktown.core.transit.TransitMode;
import kr.shkworld.shktown.core.transit.TripRecord;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.transit.TaxiPreview;
import kr.shkworld.shktown.service.transit.TaxiRides;
import kr.shkworld.shktown.service.transit.TripMessages;
import kr.shkworld.shktown.service.transit.TripPayments;
import kr.shkworld.shktown.service.transit.TripService;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * 교통 운영·시험 명령 (관리자 전용, shktown.transit.admin). 플레이어가 쓰는 흐름은 {@link TransitCommand}(/교통)이고,
 * {@code ride}는 위치 조건 없이 {@link TripService#ride}를 시험하기 위한 것이다. 요금이 실제로 빠지고 이동한다.
 * <ul>
 *   <li>{@code reload <사유...>}: transit.yml(과 locations.yml)을 다시 읽는다.</li>
 *   <li>{@code list}: 읽은 정류장·노선을 보여 준다.</li>
 *   <li>{@code history <플레이어> [쪽]}: 이용 기록. 문의를 받으면 여기서 식별번호와 결과를 확인한다.</li>
 *   <li>{@code totals [일수]}: 수단과 결과별 건수, 요금, 환불, 국고 귀속.</li>
 *   <li>{@code cells}: 택시 내부 칸의 사용 현황.</li>
 *   <li>{@code cabin <낮|밤>}: 요금과 승차장 없이 택시 뒷좌석 연출을 23초 보고 원래 자리로 돌아온다.</li>
 *   <li>{@code ride <bus> <출발 id> <도착 id> <사유...>}: 본인이 이용한다.</li>
 * </ul>
 */
public final class TransitCommands implements CommandExecutor, TabCompleter {
    private static final int PAGE_SIZE = 10;
    private static final List<String> TIMES = List.of("낮", "밤");
    private static final int MAX_DAYS = 366;
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(SEOUL);
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(SEOUL);

    private final JavaPlugin plugin;
    private final TransitSettings settings;
    private final TripService trips;
    private final TripPayments payments;
    private final TaxiRides taxis;
    private final TaxiPreview preview;
    private final Predicate<Player> using;
    private final Messages messages;
    private final kr.shkworld.shktown.service.audit.AdminAudit audit;

    /**
     * @param trips    결제 확인을 쓸 수 없으면 null (ride는 쓸 수 없다고 알린다)
     * @param payments 이용 기록을 쓸 수 없으면 null, 이때 {@code taxis}와 {@code preview}도 null
     * @param using    교통을 이용하는 중인가
     */
    public TransitCommands(JavaPlugin plugin, TransitSettings settings, TripService trips, TripPayments payments,
                           TaxiRides taxis, TaxiPreview preview, Predicate<Player> using, Messages messages,
                           kr.shkworld.shktown.service.audit.AdminAudit audit) {
        this.audit = audit;
        this.plugin = plugin;
        this.settings = settings;
        this.trips = trips;
        this.payments = payments;
        this.taxis = taxis;
        this.preview = preview;
        this.using = using;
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
            case "history" -> history(sender, args);
            case "totals" -> totals(sender, args);
            case "cells" -> cells(sender);
            case "cabin" -> cabin(sender, args);
            default -> sender.sendMessage("/shktransit reload <사유...> | list | history <플레이어> [쪽] | totals [일수] | cells | cabin <낮|밤> | ride <bus> <출발 id> <도착 id> <사유...>");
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

    private void history(CommandSender sender, String[] args) {
        int page = args.length == 3 ? number(args[2]) : 1;
        if (args.length < 2 || args.length > 3 || page < 1) {
            sender.sendMessage("/shktransit history <플레이어> [쪽]");
            return;
        }
        if (unavailable(sender)) {
            return;
        }
        var player = plugin.getServer().getOfflinePlayerIfCached(args[1]);
        if (player == null) {
            sender.sendMessage("접속한 적이 없는 플레이어입니다: " + args[1]);
            return;
        }
        payments.recent(player.getUniqueId(), PAGE_SIZE, (page - 1) * PAGE_SIZE, found -> {
            if (found == null) {
                sender.sendMessage("이용 기록을 읽지 못했습니다 (콘솔 로그 확인).");
                return;
            }
            sender.sendMessage(args[1] + " 교통 이용 기록 " + page + "쪽 (" + found.size() + "건)");
            found.forEach(trip -> sender.sendMessage(describe(trip)));
        });
    }

    static String describe(TripRecord trip) {
        var line = new StringBuilder(TIME.format(Instant.ofEpochMilli(trip.requestedAt()))).append(' ').append(trip.kind().label());
        if (!trip.route().isEmpty()) {
            line.append(' ').append(trip.route());
        }
        line.append(' ').append(trip.fromId());
        if (!trip.toId().isEmpty()) {
            line.append(" > ").append(trip.toId());
        }
        line.append(" [").append(trip.state().label());
        if (!trip.reason().isEmpty()) {
            line.append(' ').append(trip.reason());
        }
        line.append(']');
        if (trip.boardedAt().isPresent()) {
            line.append(" 탑승 ").append(CLOCK.format(Instant.ofEpochMilli(trip.boardedAt().getAsLong())));
        }
        if (trip.endedAt().isPresent()) {
            line.append(" 종료 ").append(CLOCK.format(Instant.ofEpochMilli(trip.endedAt().getAsLong())));
        }
        if (trip.distance() > 0) {
            line.append(" 거리 ").append(trip.distance());
        }
        if (trip.tickets() > 0) {
            line.append(" 표 ").append(trip.tickets()).append("장");
        }
        if (trip.fare() > 0) {
            line.append(" 요금 ").append(trip.fare()).append(" 환불 ").append(trip.refunded()).append(" 국고 ").append(trip.treasury());
        }
        return line.append(" 번호 ").append(trip.id()).toString();
    }

    private void totals(CommandSender sender, String[] args) {
        int days = args.length == 2 ? number(args[1]) : 1;
        if (args.length > 2 || days < 1 || days > MAX_DAYS) {
            sender.sendMessage("/shktransit totals [일수 1~" + MAX_DAYS + "] (1은 오늘)");
            return;
        }
        if (unavailable(sender)) {
            return;
        }
        long from = LocalDate.now(SEOUL).minusDays(days - 1L).atStartOfDay(SEOUL).toInstant().toEpochMilli();
        payments.totals(from, Long.MAX_VALUE, found -> {
            if (found == null) {
                sender.sendMessage("이용 기록을 읽지 못했습니다 (콘솔 로그 확인).");
                return;
            }
            sender.sendMessage("교통 이용 합계 (최근 " + days + "일)");
            long fare = 0, refunded = 0, treasury = 0;
            for (var total : found) {
                fare += total.fare();
                refunded += total.refunded();
                treasury += total.treasury();
                sender.sendMessage(total.kind().label() + " " + total.state().label() + (total.reason().isEmpty() ? "" : " " + total.reason())
                        + ": " + total.count() + "건, 요금 " + total.fare() + ", 환불 " + total.refunded() + ", 국고 " + total.treasury());
            }
            sender.sendMessage("모두: 요금 " + fare + ", 환불 " + refunded + ", 국고 " + treasury);
        });
    }

    private void cells(CommandSender sender) {
        if (unavailable(sender)) {
            return;
        }
        for (var kind : TaxiKind.values()) {
            sender.sendMessage((kind == TaxiKind.VIP ? "VIP 택시" : "일반 택시") + " 칸 "
                    + settings.get().taxi().plan(kind).cells().size() + "개 중 " + taxis.free(kind) + "개 비어 있음");
        }
        taxis.describe().forEach(sender::sendMessage);
    }

    private void cabin(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "common.player-only");
            return;
        }
        if (args.length != 2 || !TIMES.contains(args[1])) {
            sender.sendMessage("/shktransit cabin <낮|밤>");
            return;
        }
        if (unavailable(sender)) {
            return;
        }
        if (using.test(player)) {
            sender.sendMessage("이용 중인 교통이 끝난 뒤에 시험 운행을 할 수 있습니다.");
            return;
        }
        preview.start(player, args[1].equals("밤")).ifPresent(sender::sendMessage);
    }

    private boolean unavailable(CommandSender sender) {
        if (payments == null) {
            sender.sendMessage("이용 기록을 쓸 수 없습니다 (기동 로그 확인).");
        }
        return payments == null;
    }

    /** @return 자연수가 아니면 0 */
    private static int number(String text) {
        return text.matches("[1-9]\\d{0,3}") ? Integer.parseInt(text) : 0;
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
            case 1 -> List.of("reload", "list", "history", "totals", "cells", "cabin", "ride");
            case 2 -> args[0].equalsIgnoreCase("ride") ? List.of("bus")
                    : args[0].equalsIgnoreCase("cabin") ? TIMES
                    : args[0].equalsIgnoreCase("history") ? plugin.getServer().getOnlinePlayers().stream().map(Player::getName).toList()
                    : List.<String>of();
            case 3, 4 -> args[0].equalsIgnoreCase("ride") && TransitMode.of(args[1]).isPresent()
                    ? settings.get().network().stations(TransitMode.of(args[1]).get()).stream().map(s -> s.id()).toList()
                    : List.<String>of();
            default -> List.<String>of();
        };
        return candidates.stream().filter(candidate -> candidate.toLowerCase(Locale.ROOT).startsWith(prefix)).toList();
    }
}
