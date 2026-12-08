package kr.shkworld.shktown.service.market;

import kr.shkworld.shktown.persistence.market.MarketSchema;
import kr.shkworld.shktown.persistence.market.ShopBreakerRepository;
import kr.shkworld.shktown.persistence.market.TripMarker;

import kr.shkworld.shktown.core.economy.EconomyTypes.ActorType;
import kr.shkworld.shktown.core.economy.Actor;
import kr.shkworld.shktown.core.economy.Actor.Capability;
import kr.shkworld.shktown.service.market.ShopBreaker.Done;
import kr.shkworld.shktown.service.market.ShopBreaker.Refused;
import kr.shkworld.shktown.persistence.market.ShopBreakerRepository.EventRow;
import kr.shkworld.shktown.persistence.market.ShopBreakerRepository.Row;
import kr.shkworld.shktown.persistence.market.ShopBreakerRepository.State;
import kr.shkworld.shktown.testsupport.MutableClock;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.testsupport.SwitchableDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 상점 차단기 계약 (market.md 8, AC-010·011, 보완 2). H2와 MySQL 8.4에서 같은 테스트를 실행한다. */
abstract class ShopBreakerContract {
    private static final Logger LOGS = Logger.getLogger("ShopBreakerTest");

    @TempDir
    Path folder;
    SwitchableDataSource db;
    MutableClock clock = new MutableClock(Instant.parse("2026-12-08T06:00:00Z"));
    AtomicBoolean healthy = new AtomicBoolean(true);
    Actor admin = Actor.admin(UUID.randomUUID(), EnumSet.of(Capability.MARKET_INSPECT, Capability.MARKET_RESET));

    abstract DataSource newDatabase() throws SQLException;

    @BeforeEach
    void setUpDatabase() throws Exception {
        db = new SwitchableDataSource(newDatabase());
        MarketSchema.initialize(db);
    }

    ShopBreaker breaker() {
        var breaker = new ShopBreaker(new TripMarker(folder.resolve("market-breaker.trip")), clock, healthy::get,
                UUID::randomUUID, LOGS);
        breaker.attach(db);
        return breaker;
    }

    ShopBreaker loaded() throws SQLException {
        var breaker = breaker();
        breaker.sync();
        return breaker;
    }

    Row row() throws SQLException {
        return JdbcTransaction.run(db, c -> new ShopBreakerRepository(ShopBreaker.ID).find(c).orElseThrow());
    }

    List<EventRow> events() throws SQLException {
        return JdbcTransaction.run(db, c -> new ShopBreakerRepository(ShopBreaker.ID).recentEvents(c, 100)).reversed();
    }

    Path marker() {
        return folder.resolve("market-breaker.trip");
    }

    /** 자동 차단 하나를 DB까지 기록하고 그 version을 돌려준다. */
    long persistedTrip(ShopBreaker breaker) throws SQLException {
        assertTrue(breaker.tripDetected("이상").isPresent());
        breaker.sync();
        return row().version();
    }

    @Test
    void blockedUntilStateIsReadFromTheDatabase() throws Exception {
        var detached = new ShopBreaker(new TripMarker(marker()), clock, healthy::get, UUID::randomUUID, LOGS);
        detached.sync();
        assertFalse(detached.allowsTrades(), "DB 미설정이면 차단 (fail-closed)");

        var breaker = breaker();
        assertFalse(breaker.allowsTrades(), "읽기 전에는 차단");
        db.down = true;
        assertThrows(SQLException.class, breaker::sync);
        assertFalse(breaker.allowsTrades(), "읽기 실패면 차단");

        db.down = false;
        breaker.sync();
        assertTrue(breaker.allowsTrades());
        assertEquals(new Row(State.ALLOWED, 0, null, row().updatedAt()), row());
    }

    @Test
    void tripBlocksImmediatelyAndIsRecordedOnce() throws Exception {
        var breaker = loaded();

        var trip = breaker.tripDetected("판매 완료인데 잔액이 늘지 않음");
        assertTrue(trip.isPresent());
        assertFalse(breaker.allowsTrades(), "DB 기록 전에도 즉시 차단");
        assertTrue(Files.exists(marker()), "DB 기록 전 로컬 표식");
        assertTrue(breaker.tripDetected("두 번째").isEmpty(), "기록 대기 중이면 새 차단을 만들지 않음");

        breaker.sync();
        breaker.sync();
        assertEquals(State.BLOCKED, row().state());
        assertEquals(1, row().version());
        assertEquals(List.of("AUTO_TRIP"), events().stream().map(EventRow::eventType).toList());
        assertEquals(trip.get().tripId(), events().getFirst().tripId());
        assertEquals(ActorType.SYSTEM, events().getFirst().actorType());
        assertFalse(Files.exists(marker()), "기록 후 표식 삭제");
        assertFalse(breaker.allowsTrades());
    }

    /** 보완 2: 차단 후 DB 기록 전에 서버가 죽어도 다음 시작 때 차단이 유지된다. */
    @Test
    void tripSurvivesACrashBeforeTheDatabaseWrite() throws Exception {
        var before = loaded();
        db.down = true;
        var trip = before.tripDetected("구매 완료인데 잔액이 줄지 않음").orElseThrow();
        assertThrows(SQLException.class, before::sync);
        // 여기서 서버가 죽었다고 본다: before는 버리고 같은 데이터 폴더로 새로 시작한다.

        db.down = false;
        var after = breaker();
        after.sync();

        assertFalse(after.allowsTrades());
        assertEquals(State.BLOCKED, row().state());
        var recorded = events().getFirst();
        assertEquals(trip.tripId(), recorded.tripId());
        assertEquals(trip.at(), recorded.occurredAt(), "감지 시각 보존");
        assertTrue(recorded.note().contains("복구") && recorded.note().contains("구매 완료"));
        assertFalse(Files.exists(marker()));
    }

    @Test
    void markerThatWasAlreadyRecordedIsNotRecordedAgain() throws Exception {
        var first = loaded();
        var trip = first.tripDetected("이상").orElseThrow();
        first.sync();
        new TripMarker(marker()).write(trip); // 표식 삭제가 실패했던 상황

        var restarted = breaker();
        restarted.sync();

        assertEquals(1, events().size());
        assertFalse(Files.exists(marker()));
        assertFalse(restarted.allowsTrades());
    }

    @Test
    void unreadableMarkerIsTreatedAsAnUnknownTrip() throws Exception {
        Files.writeString(marker(), "trip_id=not-a-uuid\n");

        var breaker = breaker();
        breaker.sync();

        assertFalse(breaker.allowsTrades());
        assertEquals(State.BLOCKED, row().state());
        assertTrue(events().getFirst().note().contains("손상"));
        assertFalse(Files.exists(marker()));
    }

    @Test
    void resetChecksPermissionReasonStateAndProtection() throws Exception {
        var breaker = loaded();
        var inspector = Actor.admin(UUID.randomUUID(), EnumSet.of(Capability.MARKET_INSPECT));
        assertThrows(SecurityException.class, () -> breaker.reset(inspector, 0, "해제"));
        assertInstanceOf(Refused.class, breaker.reset(admin, 0, "해제"), "차단 상태가 아니면 거부");

        long version = persistedTrip(breaker);
        assertInstanceOf(Refused.class, breaker.reset(admin, version, " "));
        assertInstanceOf(Refused.class, breaker.reset(admin, version, "x".repeat(ShopBreaker.MAX_REASON + 1)));
        healthy.set(false);
        assertInstanceOf(Refused.class, breaker.reset(admin, version, "MeowEco 확인함"),
                "보호 기능이 비정상이면 관리자도 재개할 수 없음");
        healthy.set(true);
        assertEquals(State.BLOCKED, row().state(), "거부는 상태를 바꾸지 않음");
        assertEquals(1, events().size());

        var done = assertInstanceOf(Done.class, breaker.reset(admin, version, "MeowEco 확인함"));
        assertTrue(done.after().allowsTrades());
        assertEquals(State.ALLOWED, row().state());
        var reset = events().getLast();
        assertEquals("RESET", reset.eventType());
        assertEquals(admin.id(), reset.actorId());
        assertTrue(reset.note().contains("MeowEco 확인함"));
    }

    /** 보완 2: 비동기 기록과 관리자 해제의 경합. 관리자가 보지 못한 차단은 해제되지 않는다. */
    @Test
    void resetNeverClearsATripTheAdminHasNotSeen() throws Exception {
        var breaker = loaded();
        long seen = persistedTrip(breaker);
        assertInstanceOf(Done.class, breaker.reset(admin, seen, "1차 확인"));

        db.down = true;
        breaker.tripDetected("2차 이상").orElseThrow();
        assertThrows(SQLException.class, breaker::sync);
        db.down = false;
        assertInstanceOf(Refused.class, breaker.reset(admin, row().version(), "기록 전 해제 시도"),
                "DB에 기록되지 않은 차단이 있으면 거부");

        breaker.sync();
        assertInstanceOf(Refused.class, breaker.reset(admin, seen, "옛 version으로 해제"),
                "확인한 version이 다르면 거부");
        assertEquals(State.BLOCKED, row().state());
        assertInstanceOf(Done.class, breaker.reset(admin, row().version(), "2차 확인"));
    }

    /** 관리자가 본 차단(DB)은 그대로인데 새 차단이 아직 기록 전이면, 본 version이 맞아도 해제하지 않는다. */
    @Test
    void resetWaitsForAnUnrecordedTripEvenWhenTheVersionMatches() throws Exception {
        var breaker = loaded();
        long seen = persistedTrip(breaker);
        db.down = true;
        var unseen = breaker.tripDetected("기록 전 새 이상").orElseThrow();
        assertThrows(SQLException.class, breaker::sync);
        db.down = false;

        assertInstanceOf(Refused.class, breaker.reset(admin, seen, "본 차단 해제"));
        assertEquals(seen, row().version());
        assertEquals(List.of("AUTO_TRIP"), events().stream().map(EventRow::eventType).toList());

        breaker.sync();
        assertTrue(events().stream().anyMatch(e -> unseen.tripId().equals(e.tripId())));
        assertFalse(breaker.allowsTrades());
    }

    @Test
    void recordingRacingAResetAlwaysEndsBlocked() throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        try {
            for (int i = 0; i < 20; i++) {
                var breaker = loaded();
                long seen = row().state() == State.BLOCKED ? row().version() : persistedTrip(breaker);
                var trip = breaker.tripDetected("경합 " + i).orElseThrow();
                var start = new CountDownLatch(1);
                Future<?> recording = pool.submit(() -> {
                    start.await();
                    breaker.sync();
                    return null;
                });
                Future<ShopBreaker.Result> reset = pool.submit(() -> {
                    start.await();
                    return breaker.reset(admin, seen, "경합 해제");
                });
                start.countDown();
                recording.get();
                assertInstanceOf(Refused.class, reset.get(), "기록 대기 중 또는 version 변경으로 거부");
                assertEquals(State.BLOCKED, row().state());
                assertTrue(events().stream().anyMatch(e -> trip.tripId().equals(e.tripId())));
                assertFalse(breaker.allowsTrades());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentResetsSucceedOnce() throws Exception {
        var breaker = loaded();
        long version = persistedTrip(breaker);
        var pool = Executors.newFixedThreadPool(8);
        try {
            var start = new CountDownLatch(1);
            var results = new ArrayList<Future<ShopBreaker.Result>>();
            for (int i = 0; i < 8; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return breaker.reset(admin, version, "동시 해제");
                }));
            }
            start.countDown();
            int done = 0;
            for (var result : results) {
                if (result.get() instanceof Done) {
                    done++;
                }
            }
            assertEquals(1, done);
            assertEquals(1, events().stream().filter(e -> e.eventType().equals("RESET")).count());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void manualTripUsesTheSameDurablePath() throws Exception {
        var breaker = loaded();
        var viewer = Actor.admin(UUID.randomUUID(), EnumSet.of(Capability.MARKET_INSPECT));
        assertThrows(SecurityException.class, () -> breaker.manualTrip(viewer, "점검"));
        assertInstanceOf(Refused.class, breaker.manualTrip(admin, ""));

        db.down = true;
        var done = assertInstanceOf(Done.class, breaker.manualTrip(admin, "MeowEco 점검 예정"));
        assertTrue(done.message().contains("재시도"));
        assertFalse(breaker.allowsTrades());
        assertTrue(Files.exists(marker()));

        db.down = false;
        breaker.sync();
        var event = events().getFirst();
        assertEquals("MANUAL_TRIP", event.eventType());
        assertEquals(admin.id(), event.actorId());
        assertInstanceOf(Refused.class, breaker.manualTrip(admin, "또"), "이미 차단 상태");
    }

    @Test
    void statusRequiresInspectPermission() throws Exception {
        var breaker = loaded();
        var none = Actor.admin(UUID.randomUUID(), EnumSet.noneOf(Capability.class));
        assertThrows(SecurityException.class, () -> breaker.status(none));
        var status = breaker.status(admin);
        assertNotNull(status.database().orElseThrow());
        assertTrue(status.memory().allowsTrades());
    }
}
