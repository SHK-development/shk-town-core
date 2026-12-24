package kr.shkworld.shktown.service.bank;

import kr.shkworld.shktown.core.bank.LedgerKind;
import kr.shkworld.shktown.integration.glyphwork.OpenScreen;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.bank.BankStorage;
import kr.shkworld.shktown.task.PlayerTasks;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 은행 앱의 플레이어 쪽 흐름 (bank.md 2~3장): 송금 확인 단계, 송금 실행(비동기 → 메인 → 비동기), 거래 내역, 접속 때
 * 기타 입출금 감지와 부재 중 받은 송금 알림, 폰 앱 표시 값(PAPI) 캐시. 판단과 기록은 {@link BankTransferService}·
 * {@link MoneyLedger}가 한다.
 */
public final class BankTransfers implements Listener {
    /** 확인 단계 유효 시간 (BANK-REQ-001). */
    static final long CONFIRM_MILLIS = 30_000;
    /** 거래 내역 줄 수. 폰 화면과 /거래내역이 같다 (BANK-REQ-014). */
    static final int HISTORY_ROWS = 10;
    static final int RECENT_RECEIVERS = 5;
    /** 내역 화면을 열어 둔 동안 기타 입출금을 다시 확인하는 간격. */
    private static final long RECONCILE_MILLIS = 10_000;
    private static final long JOIN_DELAY_TICKS = 40L;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    /** 확인 대기 중인 송금. */
    /** @param balanceAfter 확인 단계를 열 때의 잔액에서 금액·수수료를 뺀 값 (폰 확인 화면 "보낸 뒤 잔액") */
    record Pending(UUID receiver, String receiverName, long amount, long fee, long balanceAfter, long expiresAt) {}

    /** 화면에서 방금 확인한 송금의 결과. HELD는 돈이 빠졌는지 운영진이 확인해야 하는 경우라 실패와 다르게 보여야 한다. */
    private enum Outcome { PENDING, DONE, FAILED, HELD }

    private record Sent(String name, long amount, Outcome outcome) {}

    /** 폰 앱 값 캐시 (DB에서 읽은 것). */
    record View(List<BankStorage.Entry> recent, long sentToday, List<String> recentReceivers) {
        static final View EMPTY = new View(List.of(), 0, List.of());
    }

    private final JavaPlugin plugin;
    private final DataSource database;
    private final PlayerTasks tasks;
    private final BankStorage storage;
    private final BankTransferService service;
    private final MoneyLedger ledger;
    private final Messages messages;
    private final String currency;
    private final ZoneId zone;
    private final Map<UUID, Pending> pending = new ConcurrentHashMap<>();
    private final Set<UUID> sending = ConcurrentHashMap.newKeySet();
    /** 마지막으로 확인한 송금. 새 송금을 시작하면 지운다. 메인 스레드에서만 쓴다. */
    private final Map<UUID, Sent> sent = new HashMap<>();
    private final Map<UUID, View> views = new ConcurrentHashMap<>();
    /** 화면이 마지막으로 기타 입출금을 확인한 시각. 메인 스레드에서만 쓴다. */
    private final Map<UUID, Long> reconciledAt = new HashMap<>();
    private final OpenScreen screen;
    /** 프로필에서 정한 받는 사람의 닉네임 */
    private final Map<UUID, String> targets = new HashMap<>();
    private String menu = "";

    public BankTransfers(JavaPlugin plugin, DataSource database, PlayerTasks tasks, BankStorage storage,
                         BankTransferService service, MoneyLedger ledger, Messages messages, String currency,
                         ZoneId zone, OpenScreen screen) {
        this.plugin = plugin;
        this.database = database;
        this.tasks = tasks;
        this.storage = storage;
        this.service = service;
        this.ledger = ledger;
        this.messages = messages;
        this.currency = currency;
        this.zone = zone;
        this.screen = screen;
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        ledger.onChange(this::refreshIfOnline);
        plugin.getServer().getOnlinePlayers().forEach(player -> welcome(player.getUniqueId()));
    }

    /** {@code /송금 <플레이어> <금액>}: 검사 후 확인 단계를 연다. 메인 스레드. */
    public void request(Player sender, String targetName, String amountText) {
        // 새 요청은 이전 확인 단계를 지운다. 거절돼도 이전 금액이 확인 화면에 남지 않게 (QA 2026-12-17)
        pending.remove(sender.getUniqueId());
        if (!sending.contains(sender.getUniqueId())) {
            sent.remove(sender.getUniqueId());
        }
        if (!service.available()) {
            messages.show(sender, text("bank.unavailable"));
            return;
        }
        if (sending.contains(sender.getUniqueId())) {
            messages.show(sender, text("bank.transfer.busy"));
            return;
        }
        var amount = kr.shkworld.shktown.core.bank.TransferRules.parseAmount(amountText);
        if (amount.isEmpty() || amount.get() <= 0) {
            messages.show(sender, text("bank.transfer.bad-amount"));
            return;
        }
        var target = target(targetName);
        if (target.isEmpty()) {
            messages.show(sender, text("bank.transfer.unknown-player", "name", targetName));
            return;
        }
        if (target.get().getUniqueId().equals(sender.getUniqueId())) {
            messages.show(sender, text("bank.transfer.self"));
            return;
        }
        var rules = service.rules();
        var refusal = rules.check(amount.get(), 0);
        if (refusal.isPresent()) {
            messages.show(sender, refusal(refusal.get(), 0));
            return;
        }
        long fee = rules.fee(amount.get());
        double balance = balance(sender);
        if (!(balance >= amount.get() + fee)) {
            messages.show(sender, text("bank.transfer.insufficient", "need", won(amount.get() + fee)));
            return;
        }
        var name = Optional.ofNullable(target.get().getName()).orElse(targetName);
        pending.put(sender.getUniqueId(), new Pending(target.get().getUniqueId(), name, amount.get(), fee,
                (long) Math.floor(balance) - amount.get() - fee, System.currentTimeMillis() + CONFIRM_MILLIS));
        sender.sendMessage(text("bank.transfer.confirm", "name", name, "amount", won(amount.get()), "fee", won(fee),
                "after", won((long) Math.floor(balance) - amount.get() - fee)));
    }

    /** 받는 사람을 정해 둔 송금 화면({@code ui.transfer-menu})의 이름. 비우면 열지 않는다. */
    public void menu(String name) {
        menu = name.trim();
    }

    /**
     * 받는 사람을 정해 두고 송금 화면을 연다. 화면은 {@code %shktown_bank_target%}으로 받는 사람을 알고, 금액 확인부터는 폰과 같다.
     *
     * @return 송금이나 화면을 쓸 수 없으면 false
     */
    public boolean open(Player sender, Player target) {
        var opener = plugin.getServer().getPluginCommand("shkui");
        if (menu.isEmpty() || !service.available() || opener == null || opener.getExecutor() == plugin) {
            return false;
        }
        targets.put(sender.getUniqueId(), target.getName());
        sender.closeInventory();
        plugin.getServer().dispatchCommand(plugin.getServer().getConsoleSender(), "shkui open " + menu + " " + sender.getName());
        return true;
    }

    /** {@code /송금 확인}. 메인 스레드. */
    public void confirm(Player sender) {
        var id = sender.getUniqueId();
        var request = pending.remove(id);
        if (request != null && !sending.contains(id)) {
            sent.put(id, new Sent(request.receiverName(), request.amount(), Outcome.FAILED)); // 아래에서 시작하면 바뀐다
        }
        if (request == null || request.expiresAt() < System.currentTimeMillis()) {
            messages.show(sender, text("bank.transfer.no-pending"));
            return;
        }
        if (!service.available()) {
            messages.show(sender, text("bank.unavailable"));
            return;
        }
        if (!sending.add(id)) {
            messages.show(sender, text("bank.transfer.busy"));
            return;
        }
        var transfer = new BankTransferService.Request(id, sender.getName(), request.receiver(), request.receiverName(),
                request.amount(), request.fee(), currency);
        var senderWork = ledger.begin(id);
        var receiverWork = ledger.begin(request.receiver());
        sent.put(id, new Sent(request.receiverName(), request.amount(), Outcome.PENDING));
        Runnable finish = () -> {
            senderWork.close();
            receiverWork.close();
            sending.remove(id);
            outcome(id, Outcome.FAILED); // 완료와 보류는 뒤이어 announce가 바꾼다
        };
        try {
            tasks.run(id, connection -> service.start(connection, transfer),
                    start -> settle(id, start, finish), () -> {
                        finish.run();
                        notify(id, text("bank.unavailable"));
                    });
        } catch (RuntimeException e) {
            finish.run();
            throw e;
        }
    }

    private void settle(UUID sender, BankTransferService.Start start, Runnable finish) {
        switch (start) {
            case BankTransferService.Start.Duplicate ignored -> {
                finish.run();
                notify(sender, startMessage(start));
            }
            case BankTransferService.Start.Refused ignored -> {
                finish.run();
                notify(sender, startMessage(start));
            }
            case BankTransferService.Start.Started started -> {
                var request = started.request();
                var online = plugin.getServer().getPlayer(request.receiver()) != null;
                var settlement = service.settle(started, this::deposit, online);
                tasks.run(request.sender(), connection -> service.record(connection, started, settlement),
                        result -> {
                            finish.run();
                            announce(started, result);
                        }, () -> {
                            finish.run();
                            plugin.getLogger().severe("송금 결과 기록 실패, 거래가 INTENT로 남음: tx=" + started.txId()
                                    + ", " + settlement + ", debit=" + started.debit());
                            held(started);
                        });
            }
        }
    }

    private void held(BankTransferService.Start.Started started) {
        outcome(started.request().sender(), Outcome.HELD);
        var sender = plugin.getServer().getPlayer(started.request().sender());
        if (sender != null) {
            messages.tellPayment(sender, started.txId(), text("bank.transfer.held"));
        }
    }

    /** 보낸 사람 화면의 결과를 바꾼다. 안내와 함께 다시 그려진다. */
    private void outcome(UUID sender, Outcome outcome) {
        sent.computeIfPresent(sender, (id, last) -> new Sent(last.name(), last.amount(), outcome));
    }

    /** 결과 안내 (메인 스레드). 거절 사유 안내는 {@link #startMessage}. */
    private void announce(BankTransferService.Start.Started started, BankTransferService.Result result) {
        var request = started.request();
        switch (result) {
            case CONFIRMED -> {
                outcome(request.sender(), Outcome.DONE);
                var sender = plugin.getServer().getPlayer(request.sender());
                if (sender != null) {
                    messages.show(sender, text("bank.transfer.sent", "name", request.receiverName(), "amount", won(request.amount()),
                            "fee", won(request.fee()), "balance", won((long) Math.floor(balance(sender)))));
                }
                tell(request.receiver(), text("bank.transfer.received", "name", request.senderName(),
                        "amount", won(request.amount())));
                ledger.committed(request.sender());
                ledger.committed(request.receiver());
            }
            case CANCELLED -> notify(request.sender(), text("bank.transfer.not-debited"));
            case REFUNDED -> notify(request.sender(), text("bank.transfer.refunded"));
            case HELD -> {
                plugin.getLogger().warning("송금 보류: tx=" + started.txId() + ", sender=" + request.sender()
                        + ", receiver=" + request.receiver() + ", debit=" + started.debit());
                held(started);
            }
        }
    }

    /** 확인 단계 이후 시작이 거절된 경우의 안내. */
    Component startMessage(BankTransferService.Start start) {
        return switch (start) {
            case BankTransferService.Start.Duplicate ignored -> text("bank.transfer.busy");
            case BankTransferService.Start.Refused refused -> refusal(refused.refusal(), refused.sentToday());
            case BankTransferService.Start.Started ignored -> Component.empty();
        };
    }

    private boolean deposit(UUID receiver, long amount) {
        var economy = economy();
        if (economy == null) {
            return false;
        }
        return economy.depositPlayer(plugin.getServer().getOfflinePlayer(receiver), amount).transactionSuccess();
    }

    /** {@code /거래내역}: 기타 입출금을 먼저 맞춘 뒤 최근 줄을 보여 준다. */
    public void history(Player player) {
        var id = player.getUniqueId();
        ledger.reconcile(id, () -> balance(player), ignored -> tasks.run(id,
                connection -> storage.recent(connection, id, HISTORY_ROWS), entries -> {
                    var online = plugin.getServer().getPlayer(id);
                    if (online == null) {
                        return;
                    }
                    online.sendMessage(text("bank.history.title", "balance", won((long) Math.floor(balance(online)))));
                    if (entries.isEmpty()) {
                        online.sendMessage(text("bank.history.empty"));
                    }
                    for (var entry : entries) {
                        online.sendMessage(text("bank.history.line", "time", time(entry.createdAt()),
                                "kind", kindName(entry.kind()), "amount", signed(entry.amount()),
                                "counterpart", entry.counterpart() == null ? "" : entry.counterpart()));
                    }
                    refreshIfOnline(id);
                }, () -> notify(id, text("bank.unavailable"))));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        var id = event.getPlayer().getUniqueId();
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> welcome(id), JOIN_DELAY_TICKS);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        var id = event.getPlayer().getUniqueId();
        pending.remove(id);
        sent.remove(id);
        views.remove(id);
        targets.remove(id);
        reconciledAt.remove(id);
    }

    /** 접속 직후: 기타 입출금 감지, 부재 중 받은 송금 알림, 표시 값 읽기. */
    private void welcome(UUID id) {
        var player = plugin.getServer().getPlayer(id);
        if (player == null) {
            return;
        }
        ledger.reconcile(id, () -> balance(player), ignored -> {
            try {
                tasks.run(id, connection -> JdbcTransaction.run(connection, c -> storage.takeUnnotified(c, id)),
                        missed -> {
                            if (missed.count() > 0) {
                                tell(id, text("bank.transfer.missed", "count", String.valueOf(missed.count()),
                                        "amount", won(missed.total())));
                            }
                            refreshIfOnline(id);
                        }, () -> {});
            } catch (RuntimeException e) {
                plugin.getLogger().warning("부재 중 송금 알림을 읽지 못했습니다: " + id + " " + e);
            }
        });
    }

    /** 표시 값 다시 읽기 (접속 중일 때만). 어느 스레드에서 불러도 된다. */
    void refreshIfOnline(UUID id) {
        if (plugin.getServer().getPlayer(id) == null) {
            return;
        }
        try {
            tasks.run(id, connection -> new View(storage.recent(connection, id, HISTORY_ROWS),
                    storage.sentOn(connection, id, service.today()),
                    storage.recentReceivers(connection, id, RECENT_RECEIVERS)), view -> {
                var player = plugin.getServer().getPlayer(id);
                if (player != null && !view.equals(views.put(id, view))) {
                    screen.redraw(player);
                }
            }, () -> {});
        } catch (RuntimeException e) {
            plugin.getLogger().warning("은행 표시 값을 읽지 못했습니다: " + id + " " + e);
        }
    }

    /**
     * 폰 앱 값 (BANK-REQ-014). key는 {@code bank_} 다음 부분이다. 모르는 키는 null.
     * 접속자 {@code online_count}, {@code online_<n>_name}(= {@code online_<n>}, 본인 제외, 이름순)도 여기서 답한다.
     */
    public String placeholder(OfflinePlayer player, String key) {
        if (!plugin.getServer().isPrimaryThread()) {
            return ""; // 메인 스레드 전용 상태·Vault를 읽는다. 비동기 호출(HUD 등)에는 값을 주지 않는다 (QA 2026-12-17).
        }
        var id = player.getUniqueId();
        if (key.startsWith("online_")) {
            var names = plugin.getServer().getOnlinePlayers().stream().filter(p -> !p.getUniqueId().equals(id))
                    .map(Player::getName).sorted(String.CASE_INSENSITIVE_ORDER).toList();
            var rest = key.substring("online_".length());
            if (rest.equals("count")) {
                return String.valueOf(names.size());
            }
            int index = index(rest.endsWith("_name") ? rest.substring(0, rest.length() - "_name".length()) : rest);
            return index < 1 ? null : index <= names.size() ? names.get(index - 1) : "";
        }
        var view = views.getOrDefault(id, View.EMPTY);
        var rules = service.rules();
        switch (key) {
            case "bank_tx_count":
                reconcileForScreen(player);
                return views.containsKey(id) ? String.valueOf(view.recent().size()) : "";
            case "bank_sent_state":
                return sent.containsKey(id) ? sent.get(id).outcome().name().toLowerCase(java.util.Locale.ROOT) : "none";
            case "bank_sent_name":
                return sent.containsKey(id) ? sent.get(id).name() : "";
            case "bank_sent_amount":
                return sent.containsKey(id) ? number(sent.get(id).amount()) : "";
            case "bank_target":
                return targets.getOrDefault(id, "");
            case "bank_balance":
                return legacy(won((long) Math.floor(balance(player))));
            case "bank_balance_raw":
                return String.valueOf((long) Math.floor(balance(player)));
            // 서식 값은 천 단위 쉼표와 "원"까지 붙는다 (메뉴는 "원"을 다시 붙이지 않는다, QA 13d-9c). _raw는 숫자 그대로
            case "bank_today_sent":
                return legacy(won(view.sentToday()));
            case "bank_today_sent_raw":
                return String.valueOf(view.sentToday());
            case "bank_limit_once":
                return legacy(won(rules.maxOnce()));
            case "bank_limit_once_raw":
                return String.valueOf(rules.maxOnce());
            case "bank_limit_day":
                return legacy(won(rules.maxDay()));
            case "bank_limit_day_raw":
                return String.valueOf(rules.maxDay());
            case "bank_fee_percent":
                return rules.feePercent().stripTrailingZeros().toPlainString();
            case "bank_pending_to":
            case "bank_pending_amount_raw":
            case "bank_pending_fee_raw":
            case "bank_pending_amount":
            case "bank_pending_fee":
            case "bank_pending_total":
            case "bank_pending_after":
            case "bank_pending_after_raw": {
                var request = pending.get(id);
                if (request == null || request.expiresAt() < System.currentTimeMillis()) {
                    return "";
                }
                // 확인 화면 표시용은 천 단위 쉼표 (L4-19와 같은 won 포맷), _raw는 숫자 그대로
                return switch (key) {
                    case "bank_pending_to" -> request.receiverName();
                    case "bank_pending_amount_raw" -> String.valueOf(request.amount());
                    case "bank_pending_fee_raw" -> String.valueOf(request.fee());
                    case "bank_pending_amount" -> legacy(won(request.amount()));
                    case "bank_pending_fee" -> legacy(won(request.fee()));
                    case "bank_pending_total" -> legacy(won(request.amount() + request.fee()));
                    case "bank_pending_after_raw" -> String.valueOf(request.balanceAfter());
                    default -> legacy(won(request.balanceAfter()));
                };
            }
            default:
                break;
        }
        if (key.startsWith("bank_last_in_")) {
            // 최근 입금 (폰 은행 앱 호버 요약): 최근 내역 중 첫 플러스 줄. 없으면 빈 값
            var field = key.substring("bank_last_in_".length());
            if (!List.of("name", "amount", "amount_raw", "time", "counterpart").contains(field)) {
                return null;
            }
            var entry = view.recent().stream().filter(e -> e.amount().signum() > 0).findFirst();
            if (entry.isEmpty()) {
                return "";
            }
            var in = entry.get();
            return switch (field) {
                case "name" -> legacy(kindName(in.kind()));
                case "amount" -> legacy(signed(in.amount()));
                case "amount_raw" -> in.amount().stripTrailingZeros().toPlainString();
                case "time" -> time(in.createdAt());
                default -> in.counterpart() == null ? "" : in.counterpart();
            };
        }
        if (key.startsWith("bank_recent_")) {
            int index = index(key.substring("bank_recent_".length()));
            return index < 1 || index > RECENT_RECEIVERS ? null
                    : index <= view.recentReceivers().size() ? view.recentReceivers().get(index - 1) : "";
        }
        if (key.startsWith("bank_tx_")) {
            var rest = key.substring("bank_tx_".length());
            int split = rest.indexOf('_');
            int index = split < 0 ? -1 : index(rest.substring(0, split));
            if (index < 1 || index > HISTORY_ROWS) {
                return null;
            }
            var field = rest.substring(split + 1);
            if (index > view.recent().size()) {
                return List.of("name", "amount", "amount_raw", "time", "counterpart").contains(field) ? "" : null;
            }
            var entry = view.recent().get(index - 1);
            return switch (field) {
                case "name" -> legacy(kindName(entry.kind()));
                case "amount" -> legacy(signed(entry.amount()));
                case "amount_raw" -> entry.amount().stripTrailingZeros().toPlainString();
                case "time" -> time(entry.createdAt());
                case "counterpart" -> entry.counterpart() == null ? "" : entry.counterpart();
                default -> null;
            };
        }
        return null;
    }

    /** 내역 화면도 /거래내역처럼 기타 입출금을 먼저 맞춘다. 새 줄이 생기면 장부 알림으로 화면이 다시 그려진다. 메인 스레드. */
    private void reconcileForScreen(OfflinePlayer player) {
        var id = player.getUniqueId();
        long now = System.currentTimeMillis();
        var last = reconciledAt.get(id);
        if (!player.isOnline() || last != null && now - last < RECONCILE_MILLIS) {
            return;
        }
        reconciledAt.put(id, now);
        ledger.reconcile(id, () -> balance(player), ignored -> { });
    }

    /** 표시 이름 (BANK-REQ-013). 모르는 종류는 이름 그대로. */
    private Component kindName(String kind) {
        return LedgerKind.of(kind).map(known -> text("bank.kind." + known.name())).orElse(Component.text(kind));
    }

    /** 부호 있는 금액 (예: "+50,000원", "-50,000원"). 원 미만은 버린다. */
    private Component signed(BigDecimal amount) {
        long value = amount.setScale(0, java.math.RoundingMode.DOWN).longValueExact();
        return text(value < 0 ? "bank.minus" : "bank.plus", "amount", number(Math.abs(value)));
    }

    private Component refusal(kr.shkworld.shktown.core.bank.TransferRules.Refusal refusal, long sentToday) {
        var rules = service.rules();
        return switch (refusal) {
            case NOT_POSITIVE -> text("bank.transfer.bad-amount");
            case OVER_ONCE -> text("bank.transfer.over-once", "limit", won(rules.maxOnce()));
            case OVER_DAY -> text("bank.transfer.over-day", "limit", won(rules.maxDay()),
                    "left", won(Math.max(0, rules.maxDay() - sentToday)));
        };
    }

    /** 접속해 있거나 이전에 접속한 적 있는 사람. 이름은 대소문자를 가리지 않는다. */
    private Optional<OfflinePlayer> target(String name) {
        Player online = plugin.getServer().getPlayerExact(name);
        if (online != null) {
            return Optional.of(online);
        }
        var cached = plugin.getServer().getOfflinePlayerIfCached(name);
        return cached != null && cached.hasPlayedBefore() ? Optional.of(cached) : Optional.empty();
    }

    private double balance(OfflinePlayer player) {
        var economy = economy();
        return economy == null ? Double.NaN : economy.getBalance(player);
    }

    private Economy economy() {
        var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
        return registration == null ? null : registration.getProvider();
    }

    private void notify(UUID id, Component message) {
        var player = plugin.getServer().getPlayer(id);
        if (player != null) {
            messages.show(player, message);
        }
    }

    /** 받은 돈, 놓친 송금, 보류처럼 채팅에 남겨야 하는 안내. */
    private void tell(UUID id, Component message) {
        var player = plugin.getServer().getPlayer(id);
        if (player != null) {
            messages.tell(player, message);
        }
    }

    private String time(long millis) {
        return TIME.format(Instant.ofEpochMilli(millis).atZone(zone));
    }

    private Component won(long amount) {
        return text("bank.won", "amount", number(amount));
    }

    private static String number(long value) {
        return NumberFormat.getIntegerInstance(Locale.US).format(value);
    }

    private static int index(String text) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private Component text(String key, Object... pairs) {
        return messages.get(key, pairs);
    }

    private static String legacy(Component component) {
        return LegacyComponentSerializer.legacySection().serialize(component);
    }
}
