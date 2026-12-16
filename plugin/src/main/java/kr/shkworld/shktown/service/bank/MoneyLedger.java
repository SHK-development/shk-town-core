package kr.shkworld.shktown.service.bank;

import kr.shkworld.shktown.core.bank.LedgerKind;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.bank.BankStorage;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 돈 이동 장부 (bank.md 3장). Core의 돈 작업은 입출금 직전에 {@link #begin}으로 진행 표시를 열고, 장부를 쓴 뒤 닫는다.
 * <ul>
 *   <li>작업 기록을 쓰는 흐름: 확정 트랜잭션 안에서 {@link #append} (BANK-REQ-011).</li>
 *   <li>Vault를 바로 부르는 흐름: 입출금 성공 뒤 {@link #recordAfter}가 비동기로 쓰고 표시를 닫는다. 장부 실패는
 *       경고만 남긴다 (돈에는 영향 없음).</li>
 * </ul>
 *
 * <p>기타 입출금 감지 ({@link #reconcile}, BANK-REQ-012): 실제 잔액을 읽을 때 진행 중인 Core 돈 작업이 없어야 하고,
 * DB 반영 직전까지 새 작업이 시작되지 않았어야 한다. 그렇지 않으면 이번 감지를 버린다 (다음 기회에 다시 한다).
 * 이렇게 해야 "Vault에는 반영됐지만 장부에는 아직 없는" 돈을 기타 입출금으로 잘못 잡지 않는다.
 */
public final class MoneyLedger implements LedgerHook {
    /** 감지를 버렸을 때 트랜잭션을 되돌리기 위한 신호. */
    private static final class Raced extends RuntimeException {
        Raced() {
            super(null, null, false, false);
        }
    }

    private final DataSource database;
    private final BankStorage storage;
    private final Executor async;
    private final Logger logger;
    private final Clock clock;
    private final Map<UUID, AtomicInteger> active = new ConcurrentHashMap<>();
    /** 플레이어별 마지막 작업 시작 순번. 전체 순번과 비교해 "읽은 뒤 시작된 작업"을 찾는다. */
    private final Map<UUID, Long> lastBegin = new ConcurrentHashMap<>();
    private final AtomicLong sequence = new AtomicLong();
    private volatile Consumer<UUID> changed = player -> {};
    /** 콜백(changed·done)을 부를 실행기. 서버에서는 메인 스레드 (콜백이 Bukkit API·PlayerTasks를 쓴다). 테스트는 바로 부른다. */
    private volatile Executor callbacks = Runnable::run;

    public MoneyLedger(DataSource database, BankStorage storage, Executor async, Logger logger, Clock clock) {
        this.database = database;
        this.storage = storage;
        this.async = async;
        this.logger = logger;
        this.clock = clock;
    }

    /** 장부가 바뀐 뒤 {@link #callbacksOn} 실행기에서 부른다. 화면 값 갱신용. */
    public void onChange(Consumer<UUID> changed) {
        this.changed = changed;
    }

    /** 콜백을 부를 실행기 (서버: 메인 스레드 예약). */
    public void callbacksOn(Executor callbacks) {
        this.callbacks = callbacks;
    }

    private void notifyChanged(UUID player) {
        callback(() -> changed.accept(player));
    }

    private void callback(Runnable task) {
        try {
            callbacks.execute(task);
        } catch (RuntimeException e) {
            // 플러그인 종료 중에는 메인 스레드 예약이 거절된다. 화면 갱신만 빠진다.
            logger.log(Level.FINE, "장부 콜백을 예약하지 못했습니다 (종료 중)", e);
        }
    }

    /** 진행 중인 Core 돈 작업 하나. 여러 번 닫아도 한 번만 반영된다. */
    public final class Work implements AutoCloseable, Ticket {
        private final UUID player;
        private final AtomicBoolean closed = new AtomicBoolean();

        private Work(UUID player) {
            this.player = player;
        }

        public UUID player() {
            return player;
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                active.get(player).decrementAndGet();
            }
        }

        @Override
        public void record(LedgerKind kind, BigDecimal amount, String counterpart, String memo) {
            recordAfter(this, kind, amount, counterpart, memo);
        }

        @Override
        public void abandon() {
            close();
        }
    }

    /** 입출금 직전에 연다. 어느 스레드에서 불러도 된다. */
    @Override
    public Work begin(UUID player) {
        lastBegin.put(player, sequence.incrementAndGet());
        active.computeIfAbsent(player, ignored -> new AtomicInteger()).incrementAndGet();
        return new Work(player);
    }

    /** 진행 중인 Core 돈 작업이 없는가. */
    public boolean quiet(UUID player) {
        var count = active.get(player);
        return count == null || count.get() == 0;
    }

    /** 확정 트랜잭션 안에서 장부를 쓴다 (작업 기록 흐름). */
    @Override
    public void append(Connection c, UUID player, LedgerKind kind, BigDecimal amount, String counterpart, String ref,
                       String memo) throws SQLException {
        storage.append(c, new BankStorage.Entry(player, kind.name(), amount, counterpart, ref, memo,
                clock.millis()));
    }

    /** 확정 트랜잭션이 커밋된 뒤 부른다: 화면 값 갱신. */
    public void committed(UUID player) {
        notifyChanged(player);
    }

    /** Vault 직접 입출금이 성공한 뒤: 비동기로 장부를 쓰고 진행 표시를 닫는다. amount는 부호 있는 금액. */
    public void recordAfter(Work work, LedgerKind kind, BigDecimal amount, String counterpart, String memo) {
        var ref = kind.name().toLowerCase(java.util.Locale.ROOT) + ":" + UUID.randomUUID();
        try {
            async.execute(() -> {
                try {
                    JdbcTransaction.run(database, c -> {
                        append(c, work.player(), kind, amount, counterpart, ref, memo);
                        return null;
                    });
                    notifyChanged(work.player());
                } catch (SQLException | RuntimeException e) {
                    logger.log(Level.WARNING, "장부 기록 실패 (돈에는 영향 없음, 다음 감지 때 기타 입출금으로 잡힘): "
                            + work.player() + " " + kind + " " + amount, e);
                } finally {
                    work.close();
                }
            });
        } catch (RuntimeException e) {
            work.close();
            logger.log(Level.WARNING, "장부 기록을 예약하지 못했습니다: " + work.player() + " " + kind, e);
        }
    }

    /** Vault 입출금 실패 등으로 장부를 쓰지 않고 끝낼 때. */
    public void abandon(Work work) {
        work.close();
    }

    /**
     * [메인 스레드] 기타 입출금 감지. 진행 중인 Core 돈 작업이 있으면 하지 않는다.
     *
     * @param balance 실제 잔액을 읽는다. 순번을 기록한 뒤에 부른다 (그 사이 시작된 작업을 찾을 수 있게)
     * @param done    감지가 끝나면(건너뜀 포함) 불린다. 남긴 OTHER 금액, 하지 않았으면 비어 있다
     */
    public void reconcile(UUID player, java.util.function.DoubleSupplier balance, Consumer<Optional<BigDecimal>> done) {
        if (!quiet(player)) {
            done.accept(Optional.empty());
            return;
        }
        long readAt = sequence.get();
        // 읽기 직전 시각(여유 1초). 그 뒤에 바뀐 거래 기록이 있으면 그 돈이 잔액에 섞였을 수 있어 건너뛴다.
        var since = clock.instant().minusSeconds(1);
        double actual = balance.getAsDouble();
        if (!Double.isFinite(actual)) {
            done.accept(Optional.empty());
            return;
        }
        var reading = BigDecimal.valueOf(actual).setScale(2, RoundingMode.HALF_UP);
        try {
            async.execute(() -> {
                Optional<BigDecimal> result;
                try {
                    result = JdbcTransaction.run(database, c -> {
                        var diff = storage.reconcile(c, player, reading, since, "other:" + UUID.randomUUID(), clock.millis());
                        // 잔액 행을 잠근 뒤 확인한다: 읽은 뒤 시작된 작업이 있으면 그 돈이 잔액에 섞였을 수 있다.
                        if (startedSince(player, readAt)) {
                            throw new Raced();
                        }
                        return diff;
                    });
                } catch (Raced raced) {
                    result = Optional.empty();
                } catch (SQLException | RuntimeException e) {
                    logger.log(Level.WARNING, "기타 입출금 감지 실패: " + player, e);
                    result = Optional.empty();
                }
                if (result.isPresent() && result.get().signum() != 0) {
                    notifyChanged(player);
                }
                var finished = result;
                callback(() -> done.accept(finished));
            });
        } catch (RuntimeException e) {
            logger.log(Level.WARNING, "기타 입출금 감지를 예약하지 못했습니다: " + player, e);
            done.accept(Optional.empty());
        }
    }

    private boolean startedSince(UUID player, long readAt) {
        return lastBegin.getOrDefault(player, 0L) > readAt || !quiet(player);
    }
}
