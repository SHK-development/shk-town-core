package kr.shkworld.shktown.service.transit;

import kr.shkworld.shktown.core.transit.BlockedState;
import kr.shkworld.shktown.core.transit.Station;
import kr.shkworld.shktown.core.transit.TransitConfig;
import kr.shkworld.shktown.core.transit.TransitMode;
import kr.shkworld.shktown.core.transit.TripDecision;
import kr.shkworld.shktown.core.transit.TripPolicy;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 교통 이용의 단일 진입점 (TRANSIT-REQ-040~042). 버스·기차·택시 어느 흐름이든 이 {@link #ride}를 거친다.
 * 순서: ① 규칙 판정(이용 불가 상태·구간·요금) [메인] → ② 잔액 확인·의도 기록·출금 [비동기] → ③ 안전한 이동 [메인]
 * → ④ 결과 기록 [비동기]: 이동했으면 확정, 이동하지 못했으면 환불. 요금은 정확히 한 번만 빠지고, 이동하지 못하면 돌려준다.
 *
 * <p>같은 플레이어의 요청이 겹치지 않도록 요청이 끝날 때까지 새 요청을 받지 않는다 ({@link TripOutcome.Busy}).
 * {@code done}은 메인 스레드에서 한 번 불린다 (플러그인이 꺼지는 중이면 불리지 않을 수 있으며, 그때는 거래가 INTENT로 남아
 * 종료 기록·점검이 다룬다).
 */
public final class TripService {
    private final JavaPlugin plugin;
    private final PlayerTasks tasks;
    private final TripFareService fares;
    private final Supplier<TransitConfig> config;
    private final Function<Player, Set<BlockedState>> activeStates;
    /** 택시 목적지 중 내비 분류에서 가져오는 것. 이용 흐름(TransitUse)의 목록·판정과 같은 함수여야 한다. */
    private final Function<Set<String>, List<Station>> taxiExtras;
    private final TripMover mover;
    private final String currency;
    /** 요청이 끝나지 않은 플레이어 (메인 스레드에서만 접근). */
    private final Set<UUID> riding = new HashSet<>();

    public TripService(JavaPlugin plugin, PlayerTasks tasks, TripFareService fares, Supplier<TransitConfig> config,
                       Function<Player, Set<BlockedState>> activeStates, Function<Set<String>, List<Station>> taxiExtras,
                       TripMover mover, String currency) {
        this.plugin = plugin;
        this.tasks = tasks;
        this.fares = fares;
        this.config = config;
        this.activeStates = activeStates;
        this.taxiExtras = taxiExtras;
        this.mover = mover;
        this.currency = currency;
    }

    /** 결제 뒤 이동 직전에 이용 불가 상태가 확인되어 이동하지 않은 사유. */
    static final String BLOCKED_AFTER_CHARGE = "blocked-after-charge";

    /** 이 서비스가 쓰는 판정 규칙 (택시 내비 목적지 포함). */
    TripPolicy policy(TransitConfig current) {
        return new TripPolicy(current, taxiExtras);
    }

    /** 메인 스레드에서 부른다. {@code done}도 메인 스레드에서 한 번 불린다. */
    public void ride(Player player, TransitMode mode, String fromStationId, String toStationId, Consumer<TripOutcome> done) {
        ride(player, mode, fromStationId, toStationId, mover, done);
    }

    /** 요금을 받은 뒤 {@code mover}로 옮긴다. 버스는 목적지로 바로 가지 않고 객실에 태우므로 이쪽을 쓴다. */
    void ride(Player player, TransitMode mode, String fromStationId, String toStationId, TripMover mover,
              Consumer<TripOutcome> done) {
        var id = player.getUniqueId();
        var current = config.get();
        var decision = policy(current).decide(mode, fromStationId, toStationId, activeStates.apply(player));
        if (decision instanceof TripDecision.Refused refused) {
            done.accept(new TripOutcome.Refused(refused.reason(), refused.state(),
                    current.fare(mode).orElse(0L)));
            return;
        }
        var accepted = (TripDecision.Accepted) decision;
        if (!fares.paymentsAvailable()) {
            done.accept(new TripOutcome.Unavailable());
            return;
        }
        if (riding.contains(id) || tasks.busy(id)) {
            done.accept(new TripOutcome.Busy());
            return;
        }
        riding.add(id);
        Consumer<TripOutcome> finish = outcome -> {
            riding.remove(id);
            log(player, accepted, outcome);
            done.accept(outcome);
        };
        var request = new TripFareService.Request(id, mode, accepted.from().id(), accepted.to().id(), accepted.fare(),
                currency);
        tasks.run(id, connection -> fares.start(connection, request), start -> {
            switch (start) {
                case TripFareService.Start.Insufficient ignored -> finish.accept(new TripOutcome.Refused(
                        kr.shkworld.shktown.core.transit.Refusal.INSUFFICIENT_FUNDS, null, accepted.fare()));
                case TripFareService.Start.Duplicate duplicate -> finish.accept(new TripOutcome.PendingEarlier(duplicate.existing()));
                case TripFareService.Start.Started started -> afterCharge(player, accepted, started, current.searchRange(),
                        mover, finish);
            }
        }, () -> finish.accept(new TripOutcome.Unavailable()));
    }

    private void afterCharge(Player player, TripDecision.Accepted accepted, TripFareService.Start.Started started,
                             int searchRange, TripMover mover, Consumer<TripOutcome> finish) {
        var early = fares.beforeMove(started);
        if (early.isPresent()) {
            record(player, accepted, started, early.get(), finish);
            return;
        }
        // 결제하는 동안 기절·도축 세션에 들어갔을 수 있다. 이동 직전에 메인 스레드에서 다시 확인하고, 막혔으면 이동 실패와 같이 환불한다.
        if (activeStates.apply(player).stream().anyMatch(config.get().blocked()::contains)) {
            record(player, accepted, started, fares.afterMove(started, new TripFareService.Move.Failed(BLOCKED_AFTER_CHARGE)),
                    finish);
            return;
        }
        try {
            mover.move(player, accepted.to(), searchRange, move ->
                    record(player, accepted, started, fares.afterMove(started, move), finish));
        } catch (RuntimeException e) {
            plugin.getLogger().log(java.util.logging.Level.WARNING, "교통 이동 중 예외, 요금을 환불합니다: tx=" + started.txId(), e);
            record(player, accepted, started,
                    fares.afterMove(started, new TripFareService.Move.Failed("exception")), finish);
        }
    }

    private void record(Player player, TripDecision.Accepted accepted, TripFareService.Start.Started started,
                        TripFareService.Settlement settlement, Consumer<TripOutcome> finish) {
        var txId = started.txId();
        tasks.run(player.getUniqueId(), connection -> fares.record(connection, started, settlement), result ->
                finish.accept(switch (result) {
                    case CONFIRMED -> new TripOutcome.Arrived(accepted.to(), accepted.fare(), txId);
                    case CANCELLED -> new TripOutcome.Unavailable();
                    case REFUNDED -> new TripOutcome.Refunded(
                            settlement instanceof TripFareService.Settlement.MoveFailed failed ? failed.reason() : "", accepted.fare());
                    case HELD -> new TripOutcome.Held(txId);
                }), () -> {
                    // 결과를 기록하지 못하면 거래는 INTENT로 남고 점검·관리자 확인 대상이 된다. 자동 환불하지 않는다.
                    plugin.getLogger().severe("교통 요금 결과 기록 실패, 거래가 INTENT로 남음: tx=" + txId + ", player="
                            + player.getUniqueId() + ", " + settlement + ", debit=" + started.debit());
                    finish.accept(settlement instanceof TripFareService.Settlement.Cancel
                            ? new TripOutcome.Unavailable()
                            : new TripOutcome.RecordFailed(settlement instanceof TripFareService.Settlement.Moved, txId));
                });
    }

    /** 이용 한 건의 결과를 서버 로그에 남긴다 (REQ-041). 운영진이 요금과 위치 이동을 대조할 수 있다. */
    private void log(Player player, TripDecision.Accepted accepted, TripOutcome outcome) {
        var line = "교통 " + accepted.mode().key() + " " + accepted.from().id() + "->" + accepted.to().id() + " 요금 "
                + accepted.fare() + " player=" + player.getName() + "(" + player.getUniqueId() + ") 결과=" + outcome;
        if (outcome instanceof TripOutcome.Held || outcome instanceof TripOutcome.RecordFailed) {
            plugin.getLogger().severe(line);
        } else if (outcome instanceof TripOutcome.Refunded) {
            plugin.getLogger().warning(line);
        } else {
            plugin.getLogger().info(line);
        }
    }
}
