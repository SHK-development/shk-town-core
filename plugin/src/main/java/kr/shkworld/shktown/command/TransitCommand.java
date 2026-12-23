package kr.shkworld.shktown.command;

import kr.shkworld.shktown.core.transit.TaxiKind;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.transit.TaxiDesk;
import kr.shkworld.shktown.service.transit.TransitScreens;
import kr.shkworld.shktown.service.transit.TransitUse;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * {@code /교통} (별칭 /버스 /기차 /택시, 이름은 [임시]). 버스는 정류장, 기차는 역, 택시는 휴대폰에서 쓴다.
 * <ul>
 *   <li>{@code /교통 이용 <목적지 ID>}: 이용한다. 택시 종류를 골랐으면 그 택시를 부른다. 이용 메뉴의 단추가 같은 명령을 실행한다.</li>
 *   <li>{@code /교통}, {@code /교통 열기}: 이용 메뉴를 연다 (메뉴가 없으면 목록). 버스에 타고 있으면 객실 화면을 연다.</li>
 *   <li>{@code /교통 버스 <노선 ID>}: 탑승을 예약한다. 버스가 서 있으면 바로 탄다.</li>
 *   <li>{@code /교통 버스취소}: 버스를 기다리다 예약을 취소하고 요금을 돌려받는다.</li>
 *   <li>{@code /교통 하차}: 하차벨. 정차 중이면 내리고 이동 중이면 다음 정류장에서 내린다.</li>
 *   <li>{@code /교통 하차 <정류장 ID>}: 내릴 정류장을 예약하거나 취소한다 (프리미엄).</li>
 *   <li>{@code /교통 기차표 <수량>}: 판매원 가까이에서 기차표를 산다.</li>
 *   <li>{@code /교통 기차취소}: 출발을 기다리던 기차를 취소한다. 표는 돌려받지 못한다.</li>
 *   <li>{@code /교통 택시 일반|VIP}: 부를 택시를 고르고 목적지 화면을 연다. 휴대폰 택시 앱의 단추가 같은 명령을 실행한다.</li>
 *   <li>{@code /교통 택시 취소}: 부른 택시를 타기 전에 취소한다.</li>
 *   <li>{@code /교통 목록}: 갈 수 있는 곳을 글로 보여 준다.</li>
 * </ul>
 */
public final class TransitCommand implements TabExecutor {
    public static final String NAME = "교통";

    private final JavaPlugin plugin;
    private final TransitUse use;
    private final TaxiDesk taxi;
    private final TransitScreens screens;
    private final Messages messages;

    public TransitCommand(JavaPlugin plugin, TransitUse use, TaxiDesk taxi, TransitScreens screens, Messages messages) {
        this.plugin = plugin;
        this.use = use;
        this.taxi = taxi;
        this.screens = screens;
        this.messages = messages;
    }

    public void enable() {
        var command = Objects.requireNonNull(plugin.getCommand(NAME), "plugin.yml에 " + NAME + " 명령이 없습니다");
        command.setExecutor(this);
        command.setTabCompleter(this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "transit-use.players-only");
            return true;
        }
        var sub = args.length == 0 ? "열기" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "열기" -> screens.open(player);
            case "목록" -> screens.list(player);
            case "버스" -> {
                if (args.length == 2) {
                    use.board(player, args[1]);
                } else {
                    messages.send(player, "transit-use.usage");
                }
            }
            case "하차" -> {
                if (args.length == 1) {
                    use.buses().ring(player);
                } else if (args.length == 2) {
                    use.buses().reserve(player, args[1]);
                } else {
                    messages.send(player, "transit-use.usage");
                }
            }
            case "기차표" -> {
                if (args.length == 2) {
                    use.buyTickets(player, args[1]);
                } else {
                    messages.send(player, "transit-use.usage");
                }
            }
            case "버스취소" -> use.cancelBus(player);
            case "기차취소" -> use.cancelTrain(player);
            case "택시" -> {
                var choice = args.length == 2 ? args[1].toLowerCase(Locale.ROOT) : "";
                switch (choice) {
                    case "일반" -> screens.taxi(player, TaxiKind.NORMAL);
                    case "vip" -> screens.taxi(player, TaxiKind.VIP);
                    case "취소" -> taxi.cancel(player);
                    default -> messages.send(player, "transit-use.usage");
                }
            }
            case "이용" -> {
                if (args.length == 2 && taxi.choosing(player)) {
                    taxi.call(player, args[1]);
                } else if (args.length == 2) {
                    use.use(player, args[1]);
                } else {
                    messages.send(player, "transit-use.usage");
                }
            }
            default -> messages.send(player, "transit-use.usage");
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            return List.of();
        }
        var typed = args[args.length - 1].toLowerCase(Locale.ROOT);
        var candidates = switch (args.length) {
            case 1 -> List.of("이용", "목록", "열기", "버스", "버스취소", "하차", "기차표", "기차취소", "택시");
            case 2 -> switch (args[0]) {
                case "택시" -> List.of("일반", "VIP", "취소");
                case "이용" -> (taxi.choosing(player) ? taxi.view(player).options() : use.view(player).options()).stream().map(option -> option.station().id()).toList();
                case "버스" -> use.view(player).arrivals().stream().map(arrival -> arrival.route().id()).toList();
                case "하차" -> use.buses().routeStops(player);
                default -> List.<String>of();
            };
            default -> List.<String>of();
        };
        return candidates.stream().filter(candidate -> candidate.toLowerCase(Locale.ROOT).startsWith(typed)).toList();
    }
}
