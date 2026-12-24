package kr.shkworld.shktown.service.transit;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.logging.Level;
import javax.sql.DataSource;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.transit.TripRecord;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.transit.TripRecords;
import kr.shkworld.shktown.service.bank.MoneyLedger;
import kr.shkworld.shktown.service.transit.TripEscrowService.Reserved;
import kr.shkworld.shktown.service.transit.TripEscrowService.Result;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * {@link TripEscrowService}를 비동기 스레드에서 부르고 결과를 메인 스레드로 돌려준다. 한 사람의 작업은 부른 순서대로 하나씩 하므로,
 * 결제 결과를 기다리지 않고 바로 취소해도 결제가 끝난 뒤에 환불한다. 진행 중인 작업은 안전 종료가 기다린다.
 *
 * <p>모든 메서드는 메인 스레드에서 부르고 {@code done}도 메인 스레드에서 불린다. 종료 중이면 불리지 않을 수 있고, 그때 끝나지 않은
 * 이용은 다음 기동 복구가 닫는다.
 */
public final class TripPayments {
    /** 결제 결과를 기록하지 못해 다시 확인한 이용의 사유. */
    static final String REASON_ERROR = "payment-error";

    private final JavaPlugin plugin;
    private final DataSource database;
    private final TripEscrowService escrow;
    private final TripRecords trips;
    private final MoneyLedger ledger;
    private final ServiceGate gate;
    private final Messages messages;
    private final Map<UUID, CompletableFuture<Void>> tails = new ConcurrentHashMap<>();
    private Instant startedAt;
    private boolean recovered;
    private boolean recovering;

    @FunctionalInterface
    interface Work<T> {
        T run(Connection connection) throws SQLException;
    }

    public TripPayments(JavaPlugin plugin, DataSource database, TripEscrowService escrow, TripRecords trips, MoneyLedger ledger,
                        ServiceGate gate, Messages messages) {
        this.plugin = plugin;
        this.database = database;
        this.escrow = escrow;
        this.trips = trips;
        this.ledger = ledger;
        this.gate = gate;
        this.messages = messages;
    }

    /** 서버가 꺼질 때 끝나지 않은 이용을 정리한다. 끝나기 전에는 새 이용을 받지 않는다. */
    public void recover(Instant startedAt) {
        this.startedAt = startedAt;
        if (recovering) {
            return;
        }
        recovering = true;
        async(connection -> {
            for (var train : trips.open(connection, TripRecord.Kind.TRAIN, startedAt.toEpochMilli())) {
                trips.close(connection, train.id(), TripRecord.State.FAILED, TripEscrowService.REASON_RESTART, 0, 0,
                        System.currentTimeMillis()); // 표는 그 사람이 접속할 때 돌려준다 (TrainRides)
            }
            return escrow.recover(connection, startedAt, (trip, error) -> plugin.getLogger().log(Level.SEVERE,
                "[교통] 기동 복구 중 오류, 이 이용은 열린 채로 둡니다: " + trip, error));
        }, null, report -> {
                    recovering = false;
                    if (report == null || !report.ran()) {
                        plugin.getLogger().warning("[교통] 기동 복구를 하지 못했습니다. 다음 이용 신청 때 다시 합니다.");
                        return;
                    }
                    recovered = true;
                    if (report.examined() > 0) {
                        plugin.getLogger().log(report.held() + report.failed() > 0 ? Level.WARNING : Level.INFO,
                                "[교통] 기동 복구: " + report);
                    }
                });
    }

    /** 새 요금을 받을 수 있는가. 기동 복구를 못 했으면 여기서 다시 시작하고 이번에는 false다. */
    boolean available() {
        if (!recovered) {
            if (startedAt != null && escrow.available()) {
                recover(startedAt);
            }
            return false;
        }
        return gate.accepting() && escrow.available();
    }

    /** 서버가 꺼지는 중인가. 이때의 접속 종료는 이용자가 나간 것이 아니므로 처리하지 않고 기동 복구에 맡긴다. */
    boolean stopping() {
        return gate.state() == ServiceGate.State.STOPPING || plugin.getServer().isStopping();
    }

    void reserve(TripRecord trip, Consumer<Reserved> done) {
        paid(trip, connection -> escrow.reserve(connection, trip), null, result -> {
            if (result == null) {
                paid(trip, connection -> escrow.resolve(connection, trip.id(), REASON_ERROR), null, resolved ->
                        plugin.getLogger().warning("[교통] 결제 오류 뒤 확인: " + resolved + ", " + describe(trip)));
            }
            done.accept(result == null ? new Reserved.Unknown() : result);
        });
    }

    void boarded(TripRecord trip) {
        long now = System.currentTimeMillis();
        chain(trip.playerId(), connection -> {
            escrow.boarded(connection, trip.id(), now);
            return true;
        }, false, ignored -> {
        });
    }

    void settle(TripRecord trip, String destination, String reason) {
        paid(trip, connection -> escrow.settle(connection, trip.id(), destination, reason), null, result -> {
            if (result != Result.SETTLED) {
                plugin.getLogger().severe("[교통] 정산하지 못했습니다(" + result + "). 열려 있으면 다음 기동 때 정산합니다: " + describe(trip));
            }
        });
    }

    /**
     * 요금을 모두 돌려주고 알린다.
     *
     * @param state   {@link TripRecord.State#CANCELLED} 또는 {@link TripRecord.State#FAILED}
     * @param message 돌려준 뒤 보낼 문구 키 ({@code <fare>})
     */
    void giveBack(Player player, TripRecord trip, TripRecord.State state, String reason, String message) {
        paid(trip, connection -> escrow.refund(connection, trip.id(), state, reason), Result.HELD, result -> {
            if (result == Result.HELD) {
                plugin.getLogger().severe("[교통] 환불을 확인하지 못했습니다: " + describe(trip));
            }
            if (player.isOnline() && result != Result.NOT_OPEN) {
                var fare = String.format("%,d", trip.fare());
                if (result == Result.HELD) {
                    messages.tellPayment(player, trip.id(), "transit.refund-held", "fare", fare);
                } else {
                    messages.tell(player, message, "fare", fare);
                }
            }
        });
    }

    /** 이용 기록만 남긴다 (돈이 움직이지 않았거나 다른 거래가 받았다). */
    void record(TripRecord trip) {
        record(trip, ignored -> {
        });
    }

    /** @param done 남겼으면 true */
    void record(TripRecord trip, Consumer<Boolean> done) {
        chain(trip.playerId(), connection -> {
            trips.insert(connection, trip);
            return true;
        }, false, done);
    }

    /** 다른 거래가 끝나는 트랜잭션 안에서 기록한다. */
    void record(Connection connection, TripRecord trip) throws SQLException {
        trips.insert(connection, trip);
    }

    /** 돈을 맡아 두지 않은 이용(기차)을 끝낸다. */
    void close(TripRecord trip, TripRecord.State state, String reason) {
        chain(trip.playerId(), connection -> trips.close(connection, trip.id(), state, reason, 0, 0, System.currentTimeMillis()),
                false, closed -> {
                    if (!closed) {
                        plugin.getLogger().warning("[교통] 이용 결과를 남기지 못했습니다(" + state + " " + reason + "): " + describe(trip));
                    }
                });
    }

    /**
     * 접속이 끊긴 동안 남은 이용의 결과. 아직 열려 있으면 서버가 끝내지 못한 것이므로 실패로 닫는다.
     *
     * @param done 기록을 읽지 못하면 null, 기록이 없으면 비어 있다
     */
    void outcome(UUID player, UUID trip, Consumer<Optional<TripRecord>> done) {
        chain(player, connection -> {
            trips.close(connection, trip, TripRecord.State.FAILED, TripEscrowService.REASON_RESTART, 0, 0, System.currentTimeMillis());
            return trips.find(connection, trip);
        }, null, done);
    }

    /** 돈이 움직이는 동안 은행 장부의 외부 입출금 감지를 멈추고, 끝나면 잔액 표시를 고친다. */
    private <T> void paid(TripRecord trip, Work<T> work, T onError, Consumer<T> done) {
        var moving = ledger.begin(trip.playerId());
        chain(trip.playerId(), connection -> {
            try {
                return work.run(connection);
            } finally {
                moving.close();
            }
        }, onError, result -> {
            moving.close();
            ledger.committed(trip.playerId());
            done.accept(result);
        });
    }

    private <T> void chain(UUID player, Work<T> work, T onError, Consumer<T> done) {
        var previous = tails.getOrDefault(player, CompletableFuture.completedFuture(null));
        var mine = new CompletableFuture<Void>();
        tails.put(player, mine);
        previous.thenRun(() -> async(connection -> {
            try {
                return work.run(connection);
            } finally {
                mine.complete(null); // 다음 작업을 먼저 예약해 안전 종료 대기 수가 0으로 내려가지 않게 한다
                tails.remove(player, mine);
            }
        }, onError, done));
    }

    /** 한 플레이어의 최근 이용. 읽지 못하면 null을 넘긴다. */
    public void recent(UUID player, int limit, int offset, Consumer<List<TripRecord>> done) {
        async(connection -> trips.recent(connection, player, limit, offset), null, done);
    }

    /** {@code from}(ms)부터 {@code until} 전까지 신청한 이용의 합계. 읽지 못하면 null을 넘긴다. */
    public void totals(long from, long until, Consumer<List<TripRecords.Total>> done) {
        async(connection -> trips.totals(connection, from, until), null, done);
    }

    private <T> void async(Work<T> work, T onError, Consumer<T> done) {
        PlayerTasks.background(plugin, () -> {
            T result;
            try (var connection = database.getConnection()) {
                result = work.run(connection);
            } catch (SQLException | RuntimeException e) {
                plugin.getLogger().log(Level.SEVERE, "[교통] 이용 기록·결제 작업 실패", e);
                result = onError;
            }
            var finished = result;
            if (plugin.isEnabled()) {
                plugin.getServer().getScheduler().runTask(plugin, () -> done.accept(finished));
            }
        });
    }

    private static String describe(TripRecord trip) {
        return trip.kind().label() + " " + trip.id() + " player=" + trip.playerName() + "(" + trip.playerId() + ") 요금 " + trip.fare();
    }
}
