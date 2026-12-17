package kr.shkworld.shktown.service.civil;

import kr.shkworld.shktown.core.civil.PoliceTeleport;
import kr.shkworld.shktown.core.civil.PoliceTeleport.Decision;
import kr.shkworld.shktown.core.transit.BlockedState;
import kr.shkworld.shktown.service.transit.SafeTeleportMover;
import kr.shkworld.shktown.service.transit.TripFareService;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Level;

/**
 * 경찰 이동의 단일 진입점 (CIVIL-REQ-026). 순서는 교통({@code TripService})과 같다: ① 규칙 판정(출근 경찰·출발 시설·이용 불가 상태)
 * [메인] → ② 잔액 확인·의도 기록·출금 [비동기] → ③ 이동 직전 재확인과 안전한 이동 [메인] → ④ 결과 기록 [비동기]: 이동했으면
 * 확정, 이동하지 못했으면 환불. 이용료는 정확히 한 번만 빠지고, 이동하지 못하면 돌려준다.
 *
 * <p>결제 절차({@link TripFareService})와 안전 도착({@link SafeTeleportMover#moveTo})은 교통과 같은 것을 거래 유형
 * {@value #TX_TYPE}으로 쓴다. 이용료의 행방은 {@code treasury.revenue-percent.POLICE_TELEPORT_FEE}가 정하며 기본 0이라
 * 소멸한다 (CIVIL-OPEN-004 미정). 같은 플레이어의 요청이 끝나기 전에는 새 요청을 받지 않는다.
 * {@code done}은 메인 스레드에서 한 번 불린다.
 */
public final class PoliceTeleportService {
    /** 거래 유형 = 장부 종류 = 수입원 이름. */
    public static final String TX_TYPE = "POLICE_TELEPORT_FEE";
    /** 거래 구간 키의 이동 종류. */
    static final String KIND = "police-tp";
    /** 결제하는 동안 조건(출근·상태·위치)이 바뀌어 이동하지 않은 사유. */
    static final String CHANGED_AFTER_CHARGE = "changed-after-charge";

    private final JavaPlugin plugin;
    private final PlayerTasks tasks;
    private final TripFareService fares;
    private final Supplier<PoliceTeleport.Config> config;
    private final Supplier<PoliceTeleport.Resolved> places;
    private final Predicate<Player> onDutyPolice;
    private final Function<Player, Set<BlockedState>> activeStates;
    private final SafeTeleportMover mover;
    private final String currency;
    /** 요청이 끝나지 않은 플레이어 (메인 스레드에서만 접근). */
    private final Set<UUID> moving = new HashSet<>();

    public PoliceTeleportService(JavaPlugin plugin, PlayerTasks tasks, TripFareService fares,
                                 Supplier<PoliceTeleport.Config> config, Supplier<PoliceTeleport.Resolved> places,
                                 Predicate<Player> onDutyPolice, Function<Player, Set<BlockedState>> activeStates,
                                 SafeTeleportMover mover, String currency) {
        this.plugin = plugin;
        this.tasks = tasks;
        this.fares = fares;
        this.config = config;
        this.places = places;
        this.onDutyPolice = onDutyPolice;
        this.activeStates = activeStates;
        this.mover = mover;
        this.currency = currency;
    }

    public PoliceTeleport.Config config() {
        return config.get();
    }

    public PoliceTeleport.Resolved places() {
        return places.get();
    }

    public boolean onDutyPolice(Player player) {
        return onDutyPolice.test(player);
    }

    /** 플레이어가 지금 있는 경찰 시설. */
    public Optional<PoliceTeleport.Place> here(Player player) {
        var at = player.getLocation();
        return places.get().at(at.getWorld() == null ? "" : at.getWorld().getName(), at.getX(), at.getY(), at.getZ());
    }

    /** 이용료를 낼 만큼 잔액이 있나 (안내용. 읽지 못하면 없다고 본다). 실제 확인은 결제 단계가 한다. */
    public boolean enoughFunds(Player player) {
        return fares.balance(player.getUniqueId(), currency)
                .map(balance -> balance.compareTo(BigDecimal.valueOf(config.get().fee())) >= 0).orElse(false);
    }

    /** 메인 스레드에서 부른다. */
    public void go(Player player, String destinationId, Consumer<PoliceTeleportOutcome> done) {
        var id = player.getUniqueId();
        var current = config.get();
        var decision = decide(player, destinationId, current);
        if (decision instanceof Decision.Refused refused) {
            done.accept(new PoliceTeleportOutcome.Refused(refused.reason(), refused.state(), current.fee()));
            return;
        }
        var accepted = (Decision.Accepted) decision;
        if (!fares.paymentsAvailable()) {
            done.accept(new PoliceTeleportOutcome.Unavailable());
            return;
        }
        if (moving.contains(id) || tasks.busy(id)) {
            done.accept(new PoliceTeleportOutcome.Busy());
            return;
        }
        moving.add(id);
        Consumer<PoliceTeleportOutcome> finish = outcome -> {
            moving.remove(id);
            log(player, accepted, current.fee(), outcome);
            done.accept(outcome);
        };
        var request = new TripFareService.Request(id, KIND, accepted.from().id(), accepted.to().id(), current.fee(),
                currency);
        tasks.run(id, connection -> fares.start(connection, request), start -> {
            switch (start) {
                case TripFareService.Start.Insufficient ignored ->
                        finish.accept(new PoliceTeleportOutcome.InsufficientFunds(current.fee()));
                case TripFareService.Start.Duplicate duplicate ->
                        finish.accept(new PoliceTeleportOutcome.PendingEarlier(duplicate.existing()));
                case TripFareService.Start.Started started -> afterCharge(player, destinationId, accepted, started, finish);
            }
        }, () -> finish.accept(new PoliceTeleportOutcome.Unavailable()));
    }

    private Decision decide(Player player, String destinationId, PoliceTeleport.Config current) {
        return PoliceTeleport.decide(current, places.get(), onDutyPolice.test(player), destinationId, here(player),
                activeStates.apply(player));
    }

    private void afterCharge(Player player, String destinationId, Decision.Accepted accepted,
                             TripFareService.Start.Started started, Consumer<PoliceTeleportOutcome> finish) {
        var early = fares.beforeMove(started);
        if (early.isPresent()) {
            record(player, accepted, started, early.get(), finish);
            return;
        }
        // 결제하는 동안 퇴근하거나 기절·이동했을 수 있다. 이동 직전에 메인 스레드에서 같은 규칙으로 다시 확인하고,
        // 막혔으면 이동 실패와 같이 환불한다.
        if (!(decide(player, destinationId, config.get()) instanceof Decision.Accepted again)
                || !again.to().id().equals(accepted.to().id())) {
            record(player, accepted, started,
                    fares.afterMove(started, new TripFareService.Move.Failed(CHANGED_AFTER_CHARGE)), finish);
            return;
        }
        try {
            var to = accepted.to();
            var target = new SafeTeleportMover.Target(to.id(), to.world(), to.x(), to.y(), to.z(), to.yaw(), to.pitch());
            mover.moveTo(player, target, config.get().searchRange(), move ->
                    record(player, accepted, started, fares.afterMove(started, move), finish));
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "경찰 이동 중 예외, 이용료를 환불합니다: tx=" + started.txId(), e);
            record(player, accepted, started, fares.afterMove(started, new TripFareService.Move.Failed("exception")),
                    finish);
        }
    }

    private void record(Player player, Decision.Accepted accepted, TripFareService.Start.Started started,
                        TripFareService.Settlement settlement, Consumer<PoliceTeleportOutcome> finish) {
        var txId = started.txId();
        var fee = started.request().fare();
        tasks.run(player.getUniqueId(), connection -> fares.record(connection, started, settlement), result ->
                finish.accept(switch (result) {
                    case CONFIRMED -> new PoliceTeleportOutcome.Arrived(accepted.to(), fee, txId);
                    case CANCELLED -> new PoliceTeleportOutcome.Unavailable();
                    case REFUNDED -> new PoliceTeleportOutcome.Refunded(
                            settlement instanceof TripFareService.Settlement.MoveFailed failed ? failed.reason() : "", fee);
                    case HELD -> new PoliceTeleportOutcome.Held(txId);
                }), () -> {
                    // 결과를 기록하지 못하면 거래는 INTENT로 남고 점검·관리자 확인 대상이 된다. 자동 환불하지 않는다.
                    plugin.getLogger().severe("경찰 이동 이용료 결과 기록 실패, 거래가 INTENT로 남음: tx=" + txId + ", player="
                            + player.getUniqueId() + ", " + settlement + ", debit=" + started.debit());
                    finish.accept(settlement instanceof TripFareService.Settlement.Cancel
                            ? new PoliceTeleportOutcome.Unavailable()
                            : new PoliceTeleportOutcome.RecordFailed(
                                    settlement instanceof TripFareService.Settlement.Moved, txId));
                });
    }

    /** 이용 한 건의 결과를 서버 로그에 남긴다. 운영진이 이용료와 위치 이동을 대조할 수 있다. */
    private void log(Player player, Decision.Accepted accepted, long fee, PoliceTeleportOutcome outcome) {
        var line = "경찰이동 " + accepted.from().id() + "->" + accepted.to().id() + " 이용료 " + fee + " player="
                + player.getName() + "(" + player.getUniqueId() + ") 결과=" + outcome;
        if (outcome instanceof PoliceTeleportOutcome.Held || outcome instanceof PoliceTeleportOutcome.RecordFailed) {
            plugin.getLogger().severe(line);
        } else if (outcome instanceof PoliceTeleportOutcome.Refunded) {
            plugin.getLogger().warning(line);
        } else {
            plugin.getLogger().info(line);
        }
    }
}
