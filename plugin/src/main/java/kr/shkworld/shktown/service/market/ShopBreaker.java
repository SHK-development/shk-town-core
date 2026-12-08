package kr.shkworld.shktown.service.market;

import kr.shkworld.shktown.persistence.market.ShopBreakerRepository;
import kr.shkworld.shktown.persistence.market.TripMarker;

import kr.shkworld.shktown.core.economy.EconomyTypes.ActorType;
import kr.shkworld.shktown.core.economy.Actor;
import kr.shkworld.shktown.core.economy.Actor.Capability;
import kr.shkworld.shktown.persistence.market.ShopBreakerRepository.EventRow;
import kr.shkworld.shktown.persistence.market.ShopBreakerRepository.Row;
import kr.shkworld.shktown.persistence.market.ShopBreakerRepository.State;
import kr.shkworld.shktown.persistence.JdbcTransaction;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 상점 거래 차단기 (market.md MARKET-DEC-001 ③, DEC-002, 8).
 *
 * <p>거래 허용 판단({@link #allowsTrades()})은 메인 스레드에서 메모리 상태로만 한다. DB는 {@link #sync()}·
 * {@link #reset}·{@link #manualTrip}에서 비동기로 읽고 쓴다.
 * <ul>
 *   <li><b>fail-closed</b>: DB 상태를 읽기 전(DB 미설정·읽기 실패 포함)에는 거래를 허용하지 않는다.</li>
 *   <li><b>차단</b>: 감지 즉시 메모리를 차단하고 로컬 표식({@link TripMarker})을 남긴 뒤, DB 기록은 성공할 때까지
 *       재시도한다. 기록 전에 서버가 죽어도 다음 시작 때 표식을 DB에 먼저 기록한다.</li>
 *   <li><b>해제</b>: 관리자만, 사유·권한 필수. 상점 보호 기능이 정상이고 DB에 기록되지 않은 차단이 없으며,
 *       관리자가 확인한 version과 DB가 같을 때만 한 번 성공한다.</li>
 *   <li><b>자산을 바꾸지 않는다</b>: 경제·인벤토리 의존성이 없다. 환불·회수·보정은 하지 않는다 (DEC-001).</li>
 * </ul>
 */
public final class ShopBreaker {
    public static final String ID = "ultimateshop";
    public static final int MAX_REASON = 400;
    private static final int MAX_NOTE = 500;
    private static final int RACE_RETRIES = 5;

    public enum TripKind { AUTO, MANUAL }

    public record Trip(UUID tripId, TripKind kind, ActorType actorType, UUID actorId, Instant at, String detail) {
        String eventType() {
            return kind == TripKind.AUTO ? "AUTO_TRIP" : "MANUAL_TRIP";
        }
    }

    public record Snapshot(boolean loaded, State state, long version, String reason, Trip pending) {
        public boolean allowsTrades() {
            return loaded && state == State.ALLOWED && pending == null;
        }
    }

    public record Status(Snapshot memory, Optional<Row> database, List<EventRow> events, boolean markerPresent) {}

    public sealed interface Result permits Done, Refused {}

    public record Done(Snapshot after, String message) implements Result {}

    public record Refused(String reason) implements Result {}

    private final ShopBreakerRepository repository = new ShopBreakerRepository(ID);
    private final TripMarker marker;
    private final Clock clock;
    private final BooleanSupplier protectionHealthy;
    private final Supplier<UUID> ids;
    private final Logger logger;
    private final Object syncLock = new Object();
    private volatile DataSource database;

    // guarded by this
    private boolean loaded;
    private State state = State.BLOCKED;
    private long version = -1;
    private String reason;
    private Trip pending;

    public ShopBreaker(TripMarker marker, Clock clock, BooleanSupplier protectionHealthy, Supplier<UUID> ids,
                       Logger logger) {
        this.marker = marker;
        this.clock = clock;
        this.protectionHealthy = protectionHealthy;
        this.ids = ids;
        this.logger = logger;
    }

    /** DB 연결이 준비되면 한 번 붙인다. 그 전에는 {@link #sync()}가 아무것도 하지 않아 계속 차단 상태다. */
    public void attach(DataSource database) {
        this.database = database;
    }

    public synchronized boolean allowsTrades() {
        return snapshotLocked().allowsTrades();
    }

    public synchronized Snapshot snapshot() {
        return snapshotLocked();
    }

    /**
     * 메인 스레드: 거래 이상을 감지했다. 메모리를 즉시 차단하고 표식을 디스크에 쓴다. 이미 기록 대기 중인 차단이
     * 있으면 새로 만들지 않는다 (빈 값). DB 기록은 호출자가 비동기로 {@link #sync()}를 부르게 한다.
     */
    public Optional<Trip> tripDetected(String detail) {
        return begin(new Trip(ids.get(), TripKind.AUTO, ActorType.SYSTEM, null, clock.instant(), note(detail)));
    }

    /** 비동기: DB 상태를 아직 못 읽었으면 읽고(남은 표식을 먼저 기록), 기록 대기 중인 차단을 DB에 쓴다. */
    public void sync() throws SQLException {
        var db = database;
        if (db == null) {
            return;
        }
        synchronized (syncLock) {
            if (!snapshot().loaded()) {
                load(db);
            }
            Trip trip;
            synchronized (this) {
                trip = pending;
            }
            if (trip != null) {
                apply(record(db, trip));
                synchronized (this) {
                    if (pending == trip) {
                        pending = null;
                    }
                }
                deleteMarker(trip.tripId());
                logger.info("상점 차단을 DB에 기록했습니다: " + trip.tripId());
            }
        }
    }

    public Status status(Actor actor) throws SQLException {
        require(actor, Capability.MARKET_INSPECT);
        var db = database;
        if (db == null) {
            return new Status(snapshot(), Optional.empty(), List.of(), marker.exists());
        }
        return JdbcTransaction.run(db, c -> new Status(snapshot(), repository.find(c),
                repository.recentEvents(c, 5), marker.exists()));
    }

    /** 운영 작업 전 상점을 미리 멈춘다. 자동 차단과 같은 경로(메모리 즉시 차단 + 표식 + DB 기록)를 쓴다. */
    public Result manualTrip(Actor actor, String reason) {
        require(actor, Capability.MARKET_RESET);
        var refused = checkReason(reason);
        if (refused != null) {
            return refused;
        }
        synchronized (this) {
            if (pending != null) {
                return new Refused("이미 DB 기록을 기다리는 차단이 있습니다.");
            }
            if (loaded && state == State.BLOCKED) {
                return new Refused("이미 차단 상태입니다 (v" + version + ").");
            }
        }
        var trip = begin(new Trip(ids.get(), TripKind.MANUAL, actor.type(), actor.id(), clock.instant(),
                note("수동 차단 by " + actor + ": " + reason.strip())));
        if (trip.isEmpty()) {
            return new Refused("이미 DB 기록을 기다리는 차단이 있습니다.");
        }
        try {
            sync();
        } catch (SQLException | RuntimeException e) {
            logger.log(Level.SEVERE, "수동 상점 차단의 DB 기록 실패 (메모리는 차단됨, 재시도함)", e);
            return new Done(snapshot(), "상점을 차단했습니다. DB 기록은 실패해 재시도합니다.");
        }
        return new Done(snapshot(), "상점을 차단했습니다.");
    }

    /**
     * 관리자 해제. {@code expectedVersion}은 관리자가 상태 조회에서 본 version이다. 그 사이 새 차단이 기록됐으면
     * 거부되어 관리자가 보지 못한 차단을 함께 해제하지 않는다.
     */
    public Result reset(Actor actor, long expectedVersion, String reason) throws SQLException {
        require(actor, Capability.MARKET_RESET);
        var refused = checkReason(reason);
        if (refused != null) {
            return refused;
        }
        if (!protectionHealthy.getAsBoolean()) {
            return new Refused("상점 보호 기능이 정상이 아니어서 해제할 수 없습니다. 원인을 해결하고 서버를 재시작하세요.");
        }
        var db = database;
        if (db == null) {
            return new Refused("DB가 연결되어 있지 않아 해제할 수 없습니다.");
        }
        synchronized (this) {
            if (!loaded) {
                return new Refused("차단기 상태를 아직 DB에서 읽지 못했습니다.");
            }
            if (pending != null) {
                return new Refused("DB에 기록되지 않은 차단이 있습니다 (" + pending.tripId() + "). 기록된 뒤 다시 확인하세요.");
            }
        }
        if (marker.exists()) {
            return new Refused("로컬 차단 표식이 남아 있습니다 (" + marker.file() + "). 기록된 뒤 다시 확인하세요.");
        }
        var now = clock.instant();
        var note = note("해제 by " + actor + ": " + reason.strip());
        var outcome = JdbcTransaction.run(db, c -> {
            var row = repository.find(c).orElseThrow(() -> new SQLException("market_breaker 행이 없습니다."));
            if (row.state() != State.BLOCKED) {
                return (Object) new Refused("차단 상태가 아닙니다 (v" + row.version() + ").");
            }
            if (row.version() != expectedVersion) {
                return new Refused("상태가 바뀌었습니다 (확인한 v" + expectedVersion + ", 현재 v" + row.version()
                        + "). 다시 조회하세요.");
            }
            if (!repository.change(c, row.version(), State.ALLOWED, null, "RESET", null, actor.type(), actor.id(),
                    note, now, now)) {
                return new Refused("그 사이 다른 처리가 먼저 상태를 바꿨습니다. 다시 조회하세요.");
            }
            return repository.find(c).orElseThrow();
        });
        if (outcome instanceof Refused r) {
            return r;
        }
        apply((Row) outcome);
        logger.warning("상점 차단 해제: " + note);
        return new Done(snapshot(), "상점 거래를 재개했습니다.");
    }

    private Optional<Trip> begin(Trip trip) {
        synchronized (this) {
            if (pending != null) {
                logger.severe("상점 이상 추가 감지 (이미 차단 기록 대기 중): " + trip.detail());
                return Optional.empty();
            }
            pending = trip;
        }
        try {
            marker.write(trip);
        } catch (IOException | RuntimeException e) {
            logger.log(Level.SEVERE, "로컬 차단 표식을 쓰지 못했습니다. DB 기록 전에 서버가 죽으면 차단이 유실될 수 있습니다.", e);
        }
        return Optional.of(trip);
    }

    private void load(DataSource db) throws SQLException {
        JdbcTransaction.run(db, c -> {
            repository.ensureRow(c, clock.instant());
            return null;
        });
        Optional<Trip> leftover;
        boolean corrupt = false;
        try {
            leftover = marker.read();
        } catch (IOException e) {
            logger.log(Level.SEVERE, "로컬 차단 표식을 읽을 수 없습니다. 내용 불명 차단으로 기록합니다.", e);
            corrupt = true;
            leftover = Optional.of(new Trip(ids.get(), TripKind.AUTO, ActorType.SYSTEM, null, clock.instant(),
                    "로컬 차단 표식 손상 (" + marker.file() + "): 이전 실행의 차단 내용을 알 수 없음"));
        }
        if (leftover.isPresent()) {
            var trip = leftover.get();
            var restored = new Trip(trip.tripId(), trip.kind(), trip.actorType(), trip.actorId(), trip.at(),
                    note("[재시작 후 로컬 표식에서 복구] " + trip.detail()));
            apply(record(db, restored));
            if (corrupt) {
                try {
                    marker.delete();
                } catch (IOException e) {
                    logger.log(Level.SEVERE, "손상된 차단 표식을 지우지 못했습니다 (다음 시작 때 다시 차단됨).", e);
                }
            } else {
                deleteMarker(trip.tripId());
            }
            logger.severe("이전 실행에서 DB에 기록되지 못한 상점 차단을 복구했습니다: " + restored.detail());
        }
        apply(JdbcTransaction.run(db, c -> repository.find(c).orElseThrow()));
    }

    /** 차단을 기록한다. 같은 차단 ID가 이미 있으면 다시 쓰지 않는다(멱등). 동시 변경과 겹치면 다시 읽고 시도한다. */
    private Row record(DataSource db, Trip trip) throws SQLException {
        for (int attempt = 0; attempt < RACE_RETRIES; attempt++) {
            var row = JdbcTransaction.run(db, c -> {
                if (repository.tripRecorded(c, trip.tripId())) {
                    return repository.find(c).orElseThrow();
                }
                var current = repository.find(c).orElseThrow(() -> new SQLException("market_breaker 행이 없습니다."));
                var now = clock.instant();
                if (!repository.change(c, current.version(), State.BLOCKED, trip.detail(), trip.eventType(),
                        trip.tripId(), trip.actorType(), trip.actorId(), trip.detail(), trip.at(), now)) {
                    return null;
                }
                return repository.find(c).orElseThrow();
            });
            if (row != null) {
                return row;
            }
        }
        throw new SQLException("차단 기록이 동시 변경과 계속 겹칩니다: " + trip.tripId());
    }

    private synchronized void apply(Row row) {
        if (!loaded || row.version() >= version) {
            state = row.state();
            version = row.version();
            reason = row.reason();
            loaded = true;
        }
    }

    private void deleteMarker(UUID tripId) {
        try {
            marker.deleteIfFor(tripId);
        } catch (IOException e) {
            logger.log(Level.WARNING, "차단 표식을 지우지 못했습니다 (다음 시작 때 이미 기록된 차단으로 확인됨).", e);
        }
    }

    private Snapshot snapshotLocked() {
        return new Snapshot(loaded, state, version, reason, pending);
    }

    private static void require(Actor actor, Capability capability) {
        if (!actor.can(capability)) {
            throw new SecurityException("권한이 없습니다: " + capability);
        }
    }

    private static Refused checkReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return new Refused("사유가 필요합니다.");
        }
        if (reason.strip().length() > MAX_REASON) {
            return new Refused("사유는 " + MAX_REASON + "자 이하여야 합니다.");
        }
        return null;
    }

    static String note(String text) {
        return text.length() <= MAX_NOTE ? text : text.substring(0, MAX_NOTE - 1) + "…";
    }
}
