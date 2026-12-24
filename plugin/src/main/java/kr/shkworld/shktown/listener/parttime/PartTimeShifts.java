package kr.shkworld.shktown.listener.parttime;

import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.parttime.PartTimePay;
import kr.shkworld.shktown.core.parttime.PartTimeWages;
import kr.shkworld.shktown.core.treasury.TreasuryTypes;
import kr.shkworld.shktown.core.treasury.TreasuryTypes.Kind;
import kr.shkworld.shktown.listener.treasury.DeficitAlerts;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.treasury.TreasuryStorage;
import kr.shkworld.shktown.service.alpha.PlayEvents;
import kr.shkworld.shktown.service.facility.FacilityStatus;
import kr.shkworld.shktown.task.PlayerTasks;
import net.kyori.adventure.text.event.ClickEvent;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/**
 * 잠수 알바 (아르바이트 기획서): 빈자리에서 근무를 시작하면 캐릭터를 고정하고(인벤토리 정리는 허용) 10분마다 국고에서
 * 급여를 지급한다. 최대 근무는 일반 3시간·프리미엄 6시간(근무 시작 때 판정), 시급 변경은 {@link PartTimeWages}. 퇴근·접속 종료·사망·순간이동·서버 종료에 근무가 끝나며, 10분을 못 채운 시간은 지급하지 않는다.
 * 자리 점유는 메모리에만 있다 (재시작하면 모든 근무가 끝난다).
 *
 * <p>급여: 국고 장부 차감(참조 = 근무 ID와 회차)을 먼저 확정하고 지갑에 지급한다. 지급에 실패하면 장부를 되돌린다.
 * 둘 사이에 서버가 죽으면 지급하지 않은 쪽으로 남는다 (중복 지급 없음, 장부와 로그로 확인).
 *
 * <p>{@code /shkjob}은 콘솔·운영진 전용(근무 시작은 시설 NPC가 실행), {@code /알바}는 본인 확인·퇴근.
 */
public final class PartTimeShifts implements Listener, CommandExecutor, FacilityStatus.Jobs {
    public static final String ADMIN = "shktown.parttime.admin";
    private static final String QUIT_COMMAND = "/알바 그만두기";

    /**
     * @param name     안내 문구에 쓰는 자리 이름
     * @param location 근무를 시작할 때 이동할 위치. null이면 서 있는 자리에서 근무하고, 내비 목적지에도 넣지 않는다
     * @param facility 시설 (알바 현황, 없으면 빈 문자열)
     * @param branch   지점 (알바 현황, 없으면 빈 문자열)
     * @param job      업무 (알바 현황, 없으면 name)
     * @param leave    자동 퇴근(근무 한도·프리미엄 만료) 때 옮길 자리 바로 앞 위치. null이면 옮기지 않는다
     *                 (개발자 주석 "바로 앞자리로 tp", T-CORE-045)
     */
    public record Seat(String name, Location location, String facility, String branch, String job, Location leave) {
        public Seat(String name, Location location, String facility, String branch, String job) {
            this(name, location, facility, branch, job, null);
        }

        public Seat(String name, Location location) {
            this(name, location, "", "", name);
        }
    }

    /** 내비 목적지 ID 앞머리. navigation.yml의 같은 ID가 먼저 읽혀 이긴다. */
    static final String NAV_PREFIX = "parttime_";

    /**
     * 위치가 있는 자리를 내비 목적지(분류 parttime, 세부 분류 = 시설)로 (개발자 주석 "근무 장소 → 내비게이션에 넣기",
     * T-CORE-045). 형식은 navigation.yml {@code destinations} 항목과 같다.
     */
    static List<Map<String, Object>> navEntries(Map<String, Seat> seats, java.util.function.Function<Location, String> world) {
        var out = new ArrayList<Map<String, Object>>();
        seats.forEach((id, seat) -> {
            var at = seat.location();
            if (at == null) {
                return;
            }
            out.add(Map.of("id", NAV_PREFIX + id, "name", seat.name(), "category", "parttime", "sub", seat.facility(),
                    "world", world.apply(at), "x", at.getX(), "y", at.getY(), "z", at.getZ()));
        });
        return out;
    }

    /** 내비에 넣을 알바 자리 (메인 스레드, 내비를 다시 읽을 때). */
    public List<Map<String, Object>> navEntries() {
        return navEntries(seats, at -> at.getWorld() == null ? "" : at.getWorld().getName());
    }

    /** 알바 현황 한 줄 (PM 지시 2026-12-17, 아르바이트 기획서 라). */
    public record SeatStatus(String id, Seat seat, boolean vacant) {}

    private static final class Shift {
        private final UUID id = UUID.randomUUID();
        private final String seat;
        private final long startedAt;
        /** 근무를 시작할 때의 급여 규칙·시급 일정. 근무 중에 설정을 다시 읽어도 이 근무는 처음 안내한 조건으로 끝낸다. */
        private final PartTimeWages wages;
        /** 근무를 시작한 자리. 근무 중에는 이 자리에 고정한다. */
        private final org.bukkit.Location anchor;
        /**
         * 6시간 근무인가. 시작할 때 프리미엄이면 true, 아니면 일반 한도(3시간)에 닿을 때 한 번 더 확인한다
         * (근무 중 구매·접속 직후 캐시 로딩 전 시작 보정, PM 2026-12-18). 근무 중 만료되면 그 시점에 반영한다
         * ({@link PartTimePay#endsWhenPremiumLapses}, 개발자 결정 2026-12-18).
         */
        private volatile boolean premium;
        private volatile int paid;
        /** 받은 급여 합계. 근무 중 시급이 바뀌면 회차마다 지급액이 다르다. */
        private volatile long total;

        private Shift(String seat, long startedAt, PartTimeWages wages, org.bukkit.Location anchor, boolean premium) {
            this.seat = seat;
            this.startedAt = startedAt;
            this.wages = wages;
            this.anchor = anchor;
            this.premium = premium;
        }
    }

    private final JavaPlugin plugin;
    private final TreasuryStorage treasury;
    private final DeficitAlerts alerts;
    private final PlayerTasks tasks;
    private volatile PartTimeWages wages;
    /** 시급 변경 시각(월요일 00:01)을 보는 벽시계. 근무 시간은 {@link #millis}(단조 시계)로 잰다. */
    private final Clock clock = Clock.systemUTC();
    /** 설정 순서를 지키는 읽기 전용 맵. 다시 읽으면 통째로 바꾼다 (화면 값은 다른 스레드에서도 읽는다). */
    private volatile Map<String, Seat> seats;
    private Runnable seatsChanged = () -> { };
    private final ServiceGate gate;
    private final Messages messages;
    private final LongSupplier millis;
    // 메뉴 placeholder가 다른 스레드에서 읽는다. 바꾸는 것은 메인 스레드뿐이다.
    private final Map<UUID, Shift> shifts = new ConcurrentHashMap<>();
    /** 알파 플레이 데이터: 근무 시작·종료 기록 (alpha-data.md ADATA-REQ-005). 연결하지 않으면 기록하지 않는다. */
    private volatile PlayEvents events = PlayEvents.NONE;
    /** 프리미엄 판정 (PREMIUM-REQ-009: 1회 최대 6시간). 연결하지 않으면 모두 일반 유저로 본다. */
    private volatile Predicate<UUID> premium = player -> false;

    private final kr.shkworld.shktown.service.audit.AdminAudit audit;

    public PartTimeShifts(JavaPlugin plugin, TreasuryStorage treasury, DeficitAlerts alerts,
                          PlayerTasks tasks, PartTimeWages wages, Map<String, Seat> seats, ServiceGate gate,
                          Messages messages, kr.shkworld.shktown.service.audit.AdminAudit audit) {
        this.audit = audit;
        this.plugin = plugin;
        this.treasury = treasury;
        this.alerts = alerts;
        this.tasks = tasks;
        this.wages = wages;
        this.seats = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(seats));
        this.gate = gate;
        this.messages = messages;
        // 벽시계가 바뀌어도 근무 시간이 흔들리지 않게 단조 시계를 쓴다.
        this.millis = () -> System.nanoTime() / 1_000_000;
    }

    public void playEvents(PlayEvents events) {
        this.events = Objects.requireNonNull(events);
    }

    public void premium(Predicate<UUID> premium) {
        this.premium = Objects.requireNonNull(premium);
    }

    /** 자리가 바뀌었을 때 할 일 (내비 목적지 갱신). */
    public void onSeatsChanged(Runnable seatsChanged) {
        this.seatsChanged = Objects.requireNonNull(seatsChanged);
    }

    /** 다시 읽은 급여 규칙·자리로 바꾼다. 진행 중인 근무는 시작할 때의 조건으로 끝까지 이어진다. 메인 스레드. */
    public void reload(PartTimeWages wages, Map<String, Seat> seats) {
        this.wages = wages;
        if (!this.seats.equals(seats)) {
            this.seats = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(seats));
            seatsChanged.run();
        }
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        Objects.requireNonNull(plugin.getCommand("shkjob"), "plugin.yml에 없는 명령: shkjob").setExecutor(this);
        Objects.requireNonNull(plugin.getCommand("알바"), "plugin.yml에 없는 명령: 알바").setExecutor(this);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 20, 20);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        return command.getName().equals("알바") ? worker(sender, args) : admin(sender, args);
    }

    private boolean worker(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("플레이어만 사용할 수 있습니다.");
            return true;
        }
        var shift = shifts.get(player.getUniqueId());
        if (shift == null) {
            messages.send(player, "parttime.not-working");
        } else if (args.length == 1 && args[0].equals("그만두기")) {
            end(player, "parttime.quit");
        } else if (args.length == 0) {
            player.sendActionBar(status(shift));
        } else {
            return false;
        }
        return true;
    }

    private boolean admin(CommandSender sender, String[] args) {
        if (!sender.hasPermission(ADMIN)) {
            sender.sendMessage("권한이 없습니다.");
            return true;
        }
        if (args.length == 1 && args[0].equalsIgnoreCase("seats")) {
            seats.forEach((id, seat) -> sender.sendMessage(" " + id + " (" + seat.name() + "): "
                    + (occupied(id) ? "근무 중" : "빈자리")));
            return true;
        }
        if (args.length < 2) {
            return false;
        }
        var player = plugin.getServer().getPlayerExact(args[1]);
        if (player == null) {
            sender.sendMessage("접속 중인 플레이어가 아닙니다: " + args[1]);
        } else if (args.length == 3 && args[0].equalsIgnoreCase("start")) {
            if (!seats.containsKey(args[2])) {
                sender.sendMessage("없는 근무 자리입니다: " + args[2]);
            } else {
                start(player, args[2]);
            }
        } else if (args.length >= 2 && args[0].equalsIgnoreCase("stop")) {
            var request = audit.request(sender, "job.stop", args, 2);
            if (request != null && shifts.containsKey(player.getUniqueId())) {
                var seat = shifts.get(player.getUniqueId()).seat;
                end(player, "parttime.quit");
                audit.recordAsync(request.done(player.getUniqueId(), player.getName(), "알바 근무 종료", seat, null));
            }
        } else {
            return false;
        }
        return true;
    }

    @Override
    public boolean working(UUID player) {
        return shifts.containsKey(player);
    }

    /** 지금 일하는 자리. 근무 중이 아니거나 설정에서 빠진 자리면 비어 있다. */
    public java.util.Optional<Seat> workingSeat(UUID player) {
        var shift = shifts.get(player);
        return shift == null ? java.util.Optional.empty() : java.util.Optional.ofNullable(seats.get(shift.seat));
    }

    @Override
    public long earned(UUID player) {
        var shift = shifts.get(player);
        return shift == null ? 0 : shift.total;
    }

    /** 지금 적용 중인 시급의 한 번 지급액. */
    @Override
    public long perPeriod() {
        return wages.perPeriodAt(clock.instant());
    }

    /** 알바 현황: 빈자리 먼저, 그다음 설정 순서. */
    public java.util.List<SeatStatus> board() {
        return seats.entrySet().stream()
                .map(entry -> new SeatStatus(entry.getKey(), entry.getValue(), !occupied(entry.getKey())))
                .sorted(java.util.Comparator.comparing(status -> !status.vacant()))
                .toList();
    }

    @Override
    public boolean hasSeat(String seat) {
        return seats.containsKey(seat);
    }

    @Override
    public boolean occupied(String seat) {
        return shifts.values().stream().anyMatch(shift -> shift.seat.equals(seat));
    }

    private void start(Player player, String seatId) {
        if (!gate.accepting()) {
            messages.show(player, gate.refusal());
            return;
        }
        if (shifts.containsKey(player.getUniqueId())) {
            messages.send(player, "parttime.already");
            return;
        }
        if (occupied(seatId)) {
            messages.send(player, "parttime.occupied");
            return;
        }
        var seat = seats.get(seatId);
        // 공중에 고정하면 비행으로 추방될 수 있다.
        if (player.isDead() || player.isInsideVehicle()
                || seat.location() == null && !player.getLocation().subtract(0, 0.1, 0).getBlock().isCollidable()) {
            messages.send(player, "parttime.not-here");
            return;
        }
        if (seat.location() != null && !player.teleport(seat.location())) {
            messages.send(player, "parttime.not-here");
            return;
        }
        boolean premium = this.premium.test(player.getUniqueId());
        var wages = this.wages;
        var pay = wages.pay();
        shifts.put(player.getUniqueId(), new Shift(seatId, millis.getAsLong(), wages, player.getLocation(), premium));
        messages.send(player, "parttime.started", "seat", seat.name(), "pay", perPeriod(),
                "minutes", pay.maxMinutes(premium), "period", pay.periodMinutes());
        player.sendMessage(messages.get("parttime.quit-button").clickEvent(ClickEvent.runCommand(QUIT_COMMAND)));
        events.record(player, "parttime_start", seatId);
    }

    private void end(Player player, String reason) {
        end(player, reason, false);
    }

    /** @param auto 자동 퇴근이면 자리의 {@code leave} 위치로 옮긴다 (근무를 먼저 끝내 이동이 근무 종료로 다시 잡히지 않는다) */
    private void end(Player player, String reason, boolean auto) {
        var shift = shifts.remove(player.getUniqueId());
        if (shift != null) {
            messages.send(player, reason, "total", shift.total);
            events.record(player, "parttime_end", reason.substring(reason.indexOf('.') + 1));
            var seat = seats.get(shift.seat);
            if (auto && seat != null && seat.leave() != null && !player.teleport(seat.leave())) {
                plugin.getLogger().warning("[알바] 자동 퇴근 위치로 옮기지 못했습니다: " + player.getName() + ", 자리 " + shift.seat);
            }
        }
    }

    private net.kyori.adventure.text.Component status(Shift shift) {
        long seconds = (millis.getAsLong() - shift.startedAt) / 1000;
        return messages.get("parttime.status", "time",
                "%d:%02d:%02d".formatted(seconds / 3600, seconds / 60 % 60, seconds % 60),
                "total", shift.total);
    }

    private void tick() {
        for (var entry : List.copyOf(shifts.entrySet())) {
            var player = plugin.getServer().getPlayer(entry.getKey());
            var shift = entry.getValue();
            var pay = shift.wages.pay();
            if (player == null) {
                shifts.remove(entry.getKey());
                continue;
            }
            // 근무 중 프리미엄 만료: 그 시점에 바로 반영한다 (개발자 결정 2026-12-18, 근무 중 구매·만료 악용 방지)
            switch (pay.premiumChange(shift.premium, premium.test(player.getUniqueId()), shift.paid)) {
                case END -> {
                    end(player, "parttime.premium-ended", true);
                    continue;
                }
                case TO_REGULAR -> {
                    shift.premium = false;
                    messages.send(player, "parttime.premium-lapsed", "minutes", pay.maxMinutes(false));
                }
                case NONE, EXTEND -> { } // 늘리기는 급여를 준 직후에만 본다
            }
            if (gate.accepting()
                    && pay.due(Duration.ofMillis(millis.getAsLong() - shift.startedAt), shift.paid, shift.premium)) {
                // 지급 시각의 시급: 월요일 00:01 뒤 처음 오는 지급부터 바뀐 시급 (기획서 3다 e)
                long amount = shift.wages.perPeriodAt(clock.instant());
                shift.paid++;
                shift.total += amount;
                pay(player.getUniqueId(), shift.id + ":" + shift.paid, shift.seat, amount);
                if (pay.premiumChange(shift.premium, premium.test(player.getUniqueId()), shift.paid)
                        == PartTimePay.PremiumChange.EXTEND) {
                    shift.premium = true;
                    messages.send(player, "parttime.extended", "minutes", pay.maxMinutes(true));
                }
                if (shift.paid >= pay.maxPeriods(shift.premium)) {
                    end(player, "parttime.finished", true);
                    continue;
                }
            }
            player.sendActionBar(status(shift));
        }
    }

    private void pay(UUID id, String ref, String seat, long amount) {
        var key = "parttime:" + ref;
        // 종료 직전이면 국고 차감 커밋 뒤 지갑 입금 콜백이 버려질 수 있다: 시작 로그와 완료 로그("급여:")를 ref로 대조한다 (QA)
        plugin.getLogger().info("[알바] 급여 처리 시작: player=" + id + ", amount=" + amount + ", " + key);
        tasks.run(id, connection -> JdbcTransaction.run(connection, c -> treasury.withdraw(c, TreasuryTypes.STATE, amount,
                Kind.WITHDRAW, key, "parttime", seat + " " + id, System.currentTimeMillis())), result -> {
            if (!result.applied()) {
                plugin.getLogger().warning("[알바] 국고 차감이 반영되지 않아 지급하지 않음: " + key + " " + result.outcome());
                return;
            }
            alerts.changed(TreasuryTypes.STATE, result.balanceAfter(), -amount);
            var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
            var offline = plugin.getServer().getOfflinePlayer(id);
            if (registration == null || !kr.shkworld.shktown.service.bank.LedgerHook.of(plugin).move(id, kr.shkworld.shktown.core.bank.LedgerKind.WAGE_PARTTIME, amount, null, seat,
                    () -> registration.getProvider().depositPlayer(offline, amount).transactionSuccess())) {
                plugin.getLogger().warning("[알바] 급여 지급 실패, 국고 반환: player=" + id + ", " + key);
                refund(id, key, amount);
                return;
            }
            // 성공 채팅은 내지 않는다: 근무 중 액션바의 받은 급여가 바뀌고, 퇴근할 때 총액을 한 줄로 알린다.
            plugin.getLogger().info("[알바] 급여: player=" + id + ", amount=" + amount + ", " + key);
        }, () -> {
            plugin.getLogger().warning("[알바] 급여를 처리하지 못했습니다: player=" + id + ", " + key);
            var player = plugin.getServer().getPlayer(id);
            if (player != null) {
                messages.send(player, "parttime.pay-failed");
            }
        });
    }

    private void refund(UUID id, String key, long amount) {
        tasks.run(id, connection -> JdbcTransaction.run(connection, c -> treasury.deposit(c, TreasuryTypes.STATE, amount,
                        Kind.DEPOSIT, key + ":refund", "parttime", "급여 지급 실패 반환", System.currentTimeMillis())),
                result -> {
                    var player = plugin.getServer().getPlayer(id);
                    if (player != null) {
                        messages.send(player, "parttime.pay-failed");
                    }
                },
                () -> plugin.getLogger().severe("[알바] 국고 반환 실패, 수동 보정 필요: " + key + " " + amount));
    }

    private void cancelIfWorking(Player player, Cancellable event) {
        if (shifts.containsKey(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        var shift = shifts.get(event.getPlayer().getUniqueId());
        if (shift != null && event.hasChangedPosition()) {
            // 직전 위치가 아니라 근무 자리로 되돌린다: 점프·달리기 중 조금씩 밀려 자리가 바뀌는 일이 없다 (CORE-17).
            var to = shift.anchor.getWorld() == event.getFrom().getWorld() ? shift.anchor.clone() : event.getFrom().clone();
            to.setYaw(event.getTo().getYaw());
            to.setPitch(event.getTo().getPitch());
            event.setTo(to);
        }
    }

    /** 다른 기능·명령이 캐릭터를 옮기면 자리를 벗어난 것이다. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        if (isPositionCorrection(event) || returnsToAnchor(event)) {
            return;
        }
        end(event.getPlayer(), "parttime.moved");
    }

    /**
     * {@link #onMove}가 이동을 되돌리면 서버가 같은 자리로 플레이어를 되돌리는 보정 텔레포트를 낸다.
     * 이것을 "다른 기능이 옮겼다"로 오인하면 걸음 입력 한 번에 근무가 끝난다 (실제 이동 패킷 재현으로 확인: 원인 PLUGIN, 출발·도착 좌표 동일).
     * 원인은 서버 버전에 따라 다르므로 보지 않고, 같은 월드·같은 좌표로 가는 텔레포트만 보정으로 본다.
     * 명령·플러그인·진주 등 실제로 위치가 바뀌는 이동은 그대로 근무를 끝낸다.
     */
    /**
     * 근무 자리(0.5블록 안)로 가는 텔레포트는 자리 고정 보정이다. 점프 중이면 보정 출발·도착 높이가 달라
     * {@link #isPositionCorrection}만으로는 걸러지지 않아, 몇 번 움직이면 근무가 끝나던 문제가 있었다 (CORE-17).
     */
    private boolean returnsToAnchor(PlayerTeleportEvent event) {
        var shift = shifts.get(event.getPlayer().getUniqueId());
        var to = event.getTo();
        return shift != null && to != null && to.getWorld() == shift.anchor.getWorld()
                && to.distanceSquared(shift.anchor) < 0.25;
    }

    private static boolean isPositionCorrection(PlayerTeleportEvent event) {
        var from = event.getFrom();
        var to = event.getTo();
        return to != null && from.getWorld() == to.getWorld() && from.distanceSquared(to) < 1.0E-6;
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onInteract(PlayerInteractEvent event) {
        cancelIfWorking(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        cancelIfWorking(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onInteractAtEntity(PlayerInteractAtEntityEvent event) {
        cancelIfWorking(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onBreak(BlockBreakEvent event) {
        cancelIfWorking(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onPlace(BlockPlaceEvent event) {
        cancelIfWorking(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onDrop(PlayerDropItemEvent event) {
        cancelIfWorking(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onConsume(PlayerItemConsumeEvent event) {
        cancelIfWorking(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onAttack(EntityDamageByEntityEvent event) {
        var damager = event.getDamager() instanceof Projectile projectile ? projectile.getShooter() : event.getDamager();
        if (damager instanceof Player player) {
            cancelIfWorking(player, event);
        }
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        end(event.getEntity(), "parttime.moved");
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        if (shifts.remove(event.getPlayer().getUniqueId()) != null) {
            events.record(event.getPlayer(), "parttime_end", "disconnect");
        }
    }
}
