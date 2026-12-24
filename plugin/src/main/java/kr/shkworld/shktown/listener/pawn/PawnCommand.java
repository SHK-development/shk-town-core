package kr.shkworld.shktown.listener.pawn;

import kr.shkworld.shktown.core.pawn.PawnAccess;
import kr.shkworld.shktown.core.pawn.PawnCommandLine;
import kr.shkworld.shktown.core.pawn.PawnCommandLine.Request;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * 플레이어 명령 {@code /전당포 판매 <상품> <1|전부>}, {@code /전당포 교환 <다발 ID>}, {@code /전당포 개봉 <아이템>},
 * {@code /전당포 구매 <돋보기|라이센스>}.
 * 전당포 화면(Glyphwork)의 버튼이 보내며, 화면이 보낸 값은 믿지 않고 거래 때 모두 다시 판정한다 ({@link PawnService}).
 * 화면 상자 GUI와 같은 한 길을 쓰므로 판정·장부·기록이 둘로 갈라지지 않는다. 결과는 채팅으로 알린다.
 *
 * <p>쓸 수 있는 사람은 최근에 전당포 화면을 열고 그 자리 근처에 있는 사람이다 ({@link PawnAccess}).
 *
 * <p>{@code 개봉}은 대리 감정 화면({@link AppraisalSessions})을 그 아이템을 고른 채로 연다. 12-18 개정 전의 무료 개봉은
 * 감정료·돋보기·확률이 있는 대리 감정으로 바뀌었으므로(POL-096·097) 명령으로 돈 없이 바로 열지 않는다.
 */
final class PawnCommand implements CommandExecutor, TabCompleter {
    private final JavaPlugin plugin;
    private final Messages messages;
    private final PawnService service;
    private final PawnAccess access;
    private final Supplier<AppraisalSessions> sessions;
    private final Predicate<Player> helpless;
    private final Purchases purchases;

    /** 구매 버튼이 하는 일 ({@link Pawnshop}의 상자 화면과 같은 처리). */
    interface Purchases {
        void magnifier(Player player);

        void license(Player player);
    }

    PawnCommand(JavaPlugin plugin, Messages messages, PawnService service, PawnAccess access,
                Supplier<AppraisalSessions> sessions, Predicate<Player> helpless, Purchases purchases) {
        this.plugin = plugin;
        this.messages = messages;
        this.service = service;
        this.access = access;
        this.sessions = sessions;
        this.helpless = helpless;
        this.purchases = purchases;
    }

    void register() {
        var command = Objects.requireNonNull(plugin.getCommand("전당포"), "plugin.yml에 없는 명령: 전당포");
        command.setExecutor(this);
        command.setTabCompleter(this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "pawnshop.cmd-players-only");
            return true;
        }
        var request = PawnCommandLine.parse(args);
        if (request == Request.Usage.INSTANCE) {
            messages.send(player, "pawnshop.cmd-usage");
            return true;
        }
        if (helpless.test(player)) {
            messages.send(player, "pawnshop.cmd-helpless");
            return true;
        }
        if (service.refuseIfClosed(player) || !allowed(player)) {
            return true;
        }
        switch (request) {
            case Request.Sell sell -> sell(player, sell);
            case Request.Exchange exchange -> service.exchange(player, exchange.bundleId());
            case Request.Open open -> open(player, open);
            case Request.BuyMagnifier buy -> purchases.magnifier(player);
            case Request.BuyLicense buy -> purchases.license(player);
            case Request.Usage usage -> messages.send(player, "pawnshop.cmd-usage");
        }
        return true;
    }

    private boolean allowed(Player player) {
        var at = player.getLocation();
        var verdict = access.check(player.getUniqueId(),
                new PawnAccess.Spot(at.getWorld().getName(), at.getX(), at.getY(), at.getZ()), System.currentTimeMillis());
        switch (verdict) {
            case NO_SESSION -> messages.send(player, "pawnshop.cmd-no-session");
            case TOO_FAR -> messages.send(player, "pawnshop.cmd-too-far");
            case OK -> {
                return true;
            }
        }
        return false;
    }

    private void sell(Player player, Request.Sell request) {
        var item = PawnCommandLine.resolve(service.rules().prices().keySet(), request.item());
        if (item.isEmpty()) {
            refusedNotBuyable(player);
            return;
        }
        service.sell(player, item.get(), request.all());
    }

    private void open(Player player, Request.Open request) {
        var screen = sessions.get();
        if (screen == null) {
            messages.send(player, "appraisal.unavailable");
            return;
        }
        var item = PawnCommandLine.resolve(screen.targets(), request.item());
        if (item.isEmpty()) {
            refusedNotBuyable(player);
            return;
        }
        if (CustomItems.count(player, item.get()) < 1) {
            messages.send(player, "pawnshop.refused-not-enough");
            return;
        }
        if (!screen.openProxy(player, item.get())) {
            refusedNotBuyable(player);
        }
    }

    private void refusedNotBuyable(Player player) {
        messages.send(player, "pawnshop.refused-not-buyable");
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!(sender instanceof Player player)) {
            return List.of();
        }
        var prefix = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
        List<String> candidates = switch (args.length) {
            case 1 -> List.of(PawnCommandLine.SELL, PawnCommandLine.EXCHANGE, PawnCommandLine.OPEN, PawnCommandLine.BUY);
            case 2 -> switch (args[0]) {
                case PawnCommandLine.SELL -> service.rules().prices().keySet().stream()
                        .filter(id -> !service.missing().contains(id)).map(PawnCommandLine::shortId).toList();
                case PawnCommandLine.EXCHANGE -> service.exchangeableIds(player.getUniqueId());
                case PawnCommandLine.OPEN -> {
                    var screen = sessions.get();
                    yield screen == null ? List.<String>of() : screen.targets().stream().map(PawnCommandLine::shortId).toList();
                }
                case PawnCommandLine.BUY -> List.of(PawnCommandLine.MAGNIFIER, PawnCommandLine.LICENSE);
                default -> List.of();
            };
            case 3 -> args[0].equals(PawnCommandLine.SELL) ? List.of("1", PawnCommandLine.ALL) : List.of();
            default -> List.of();
        };
        return candidates.stream().filter(candidate -> candidate.toLowerCase(Locale.ROOT).startsWith(prefix)).toList();
    }
}
