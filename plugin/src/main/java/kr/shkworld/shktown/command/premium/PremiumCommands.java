package kr.shkworld.shktown.command.premium;

import kr.shkworld.shktown.command.credit.CreditShopCommands;
import kr.shkworld.shktown.listener.premium.PremiumEnder;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.premium.PremiumStorage;
import kr.shkworld.shktown.service.premium.PremiumPurchase;
import kr.shkworld.shktown.service.premium.PremiumStatus;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@code /엔더창고}(폰 프리미엄 앱 버튼이 부름, PREMIUM-REQ-003), {@code /프리미엄}(상태), {@code /프리미엄 구매} →
 * {@code /프리미엄 구매 확인}(폰 크레딧 앱 CD 상점 버튼이 부름, 30초 안에 확인, {@code 구매 조용히}는 채팅 없이 확인 대기만), 운영 명령 {@code /shkpremium give <플레이어> <일> <사유...>},
 * {@code /shkpremium info <플레이어>} (테스트·보상용). 지급은 남은 기간 뒤에 더한다.
 */
public final class PremiumCommands {
    static final String ADMIN_PERMISSION = "shktown.premium.admin";
    static final int MAX_DAYS = 3650;
    private static final long CONFIRM_MILLIS = 30_000;

    /** 확인 화면에서 본 만료 시각. 이것이 그대로일 때만 산다. */
    private record Pending(long expiresAt, long until) {}

    private final JavaPlugin plugin;
    private final PlayerTasks tasks;
    private final PremiumStorage storage;
    private final PremiumStatus status;
    private final PremiumEnder ender;
    /** 크레딧 저장소가 없으면 null (구매를 막는다). */
    private final PremiumPurchase purchase;
    private final Messages messages;
    private final kr.shkworld.shktown.service.audit.AdminAudit audit;
    private final Map<UUID, Pending> pending = new ConcurrentHashMap<>();

    public PremiumCommands(JavaPlugin plugin, PlayerTasks tasks, PremiumStorage storage, PremiumStatus status,
                           PremiumEnder ender, PremiumPurchase purchase, Messages messages, kr.shkworld.shktown.service.audit.AdminAudit audit) {
        this.audit = audit;
        this.plugin = plugin;
        this.tasks = tasks;
        this.storage = storage;
        this.status = status;
        this.ender = ender;
        this.purchase = purchase;
        this.messages = messages;
    }

    public void enable() {
        Objects.requireNonNull(plugin.getCommand("엔더창고"), "plugin.yml에 없는 명령: 엔더창고")
                .setExecutor((sender, command, label, args) -> {
                    if (sender instanceof Player player) {
                        ender.open(player);
                    } else {
                        sender.sendMessage(messages.get("common.player-only"));
                    }
                    return true;
                });
        Objects.requireNonNull(plugin.getCommand("프리미엄"), "plugin.yml에 없는 명령: 프리미엄")
                .setExecutor((sender, command, label, args) -> {
                    if (!(sender instanceof Player player)) {
                        sender.sendMessage(messages.get("common.player-only"));
                    } else if (args.length == 0) {
                        show(player);
                    } else if (args[0].equals("구매") && args.length <= 2) {
                        buy(player, args.length == 2 && args[1].equals("확인"),
                                args.length == 2 && args[1].equals(CreditShopCommands.QUIET));
                    } else {
                        player.sendMessage(messages.get("premium.usage"));
                    }
                    return true;
                });
        Objects.requireNonNull(plugin.getCommand("shkpremium"), "plugin.yml에 없는 명령: shkpremium")
                .setExecutor((sender, command, label, args) -> {
                    admin(sender, args);
                    return true;
                });
    }

    private void show(Player player) {
        var id = player.getUniqueId();
        tasks.run(player, c -> storage.expiresAt(c, id), expires -> {
            long at = expires.orElse(0);
            status.remember(id, at);
            player.sendMessage(at > status.now()
                    ? messages.get("premium.status-active", "until", status.until(at),
                            "remaining", status.placeholder(player, "premium_remaining"))
                    : messages.get("premium.status-inactive"));
        }, () -> player.sendMessage(messages.get("premium.unavailable")));
    }

    /**
     * 처음(또는 확인이 지났으면)에는 가격과 새 만료 시각을 보여 주고, 30초 안의 확인으로 산다.
     * {@code quiet}(구매 조용히)는 확인 대기만 만들고 채팅을 보내지 않는다(폰 메뉴가 자체 확인 화면을 띄운다).
     */
    private void buy(Player player, boolean confirmed, boolean quiet) {
        if (purchase == null) {
            player.sendMessage(messages.get("premium.unavailable"));
            return;
        }
        var id = player.getUniqueId();
        var quoted = pending.get(id);
        if (confirmed && quoted != null && quoted.until() >= System.currentTimeMillis()) {
            pending.remove(id);
            long now = status.now();
            tasks.runSelfConnecting(id, () -> purchase.buy(id, quoted.expiresAt(), now), outcome -> {
                switch (outcome.result()) {
                    case PURCHASED -> {
                        status.remember(id, outcome.expiresAt());
                        plugin.getLogger().info("프리미엄 이용권 구매: " + id + " -" + purchase.price() + "CD → "
                                + status.until(outcome.expiresAt()));
                        player.sendMessage(messages.get("premium.purchased", "until", status.until(outcome.expiresAt()),
                                "balance", outcome.balance()));
                    }
                    case INSUFFICIENT -> player.sendMessage(messages.get("premium.insufficient",
                            "price", purchase.price(), "balance", outcome.balance()));
                    case CHANGED -> player.sendMessage(messages.get("premium.changed"));
                }
            }, () -> player.sendMessage(messages.get("premium.unavailable")));
            return;
        }
        tasks.runSelfConnecting(id, () -> purchase.quote(id), quote -> {
            long now = status.now();
            long next = PremiumStorage.extended(quote.expiresAt(), purchase.length(), now);
            pending.put(id, new Pending(quote.expiresAt(), System.currentTimeMillis() + CONFIRM_MILLIS));
            if (quiet) {
                return;
            }
            player.sendMessage(messages.get(quote.expiresAt() > now ? "premium.confirm-extend" : "premium.confirm",
                    "days", purchase.length().toDays(), "price", purchase.price(), "balance", quote.balance(),
                    "until", status.until(next)));
        }, () -> player.sendMessage(messages.get("premium.unavailable")));
    }

    private void admin(CommandSender sender, String[] args) {
        if (!sender.hasPermission(ADMIN_PERMISSION)) {
            sender.sendMessage(messages.get("common.no-permission"));
            return;
        }
        if (args.length >= 3 && args[0].equalsIgnoreCase("give")) {
            give(sender, args);
            return;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("info")) {
            info(sender, args[1]);
            return;
        }
        sender.sendMessage("/shkpremium give <플레이어> <일> <사유...> | info <플레이어>");
    }

    private OfflinePlayer target(CommandSender sender, String name) {
        OfflinePlayer target = plugin.getServer().getPlayerExact(name);
        if (target == null) {
            target = plugin.getServer().getOfflinePlayerIfCached(name);
        }
        if (target == null || !(target.isOnline() || target.hasPlayedBefore())) {
            sender.sendMessage("접속한 적 없는 플레이어입니다: " + name);
            return null;
        }
        return target;
    }

    private void give(CommandSender sender, String[] args) {
        String name = args[1];
        String daysText = args[2];
        int days;
        try {
            days = Integer.parseInt(daysText);
        } catch (NumberFormatException e) {
            days = 0;
        }
        if (days < 1 || days > MAX_DAYS) {
            sender.sendMessage("기간은 1~" + MAX_DAYS + "일 정수여야 합니다.");
            return;
        }
        var target = target(sender, name);
        if (target == null) {
            return;
        }
        var request = audit.request(sender, "premium.give", args, 3);
        if (request == null) {
            return;
        }
        var id = target.getUniqueId();
        var length = Duration.ofDays(days);
        long now = status.now();
        tasks.run(id, c -> JdbcTransaction.run(c, tx -> {
            var before = storage.expiresAt(tx, id);
            long expires = storage.extend(tx, id, length, now);
            audit.record(tx, request.done(id, name, "프리미엄 +" + length.toDays() + "일",
                    before.isPresent() && before.getAsLong() > now ? status.until(before.getAsLong()) : "없음",
                    status.until(expires)));
            return expires;
        }), expires -> {
            status.remember(id, expires);
            sender.sendMessage(name + " 프리미엄 +" + length.toDays() + "일, 만료 " + status.until(expires));
            var online = plugin.getServer().getPlayer(id);
            if (online != null) {
                online.sendMessage(messages.get("premium.granted", "until", status.until(expires)));
            }
        }, () -> sender.sendMessage("프리미엄 지급 실패 (DB). 서버 로그를 확인하세요."));
    }

    private void info(CommandSender sender, String name) {
        var target = target(sender, name);
        if (target == null) {
            return;
        }
        var id = target.getUniqueId();
        tasks.run(id, c -> storage.expiresAt(c, id), expires -> {
            if (expires.isEmpty()) {
                sender.sendMessage(name + ": 프리미엄 기록 없음");
                return;
            }
            var active = expires.getAsLong() > status.now();
            sender.sendMessage(name + ": " + (active ? "프리미엄" : "만료") + ", 만료 " + status.until(expires.getAsLong()));
        }, () -> sender.sendMessage("조회 실패 (DB). 서버 로그를 확인하세요."));
    }
}
