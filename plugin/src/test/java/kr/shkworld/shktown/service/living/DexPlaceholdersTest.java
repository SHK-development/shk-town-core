package kr.shkworld.shktown.service.living;

import kr.shkworld.shktown.persistence.living.DexContent;
import kr.shkworld.shktown.persistence.living.LifeRecords;
import kr.shkworld.shktown.testsupport.SwitchableDataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 폰 도감 앱 값: 형식, 빈 값 규칙, 5초 캐시와 비동기 읽기, 퇴장 정리. */
class DexPlaceholdersTest {
    private final UUID player = UUID.randomUUID();
    private final AtomicLong now = new AtomicLong(1_000_000);
    private final List<Runnable> queued = new ArrayList<>();
    private SwitchableDataSource db;
    private LifeRecords records;
    private boolean mainThread = true;

    @BeforeEach
    void setUp() throws Exception {
        var h2 = new JdbcDataSource();
        h2.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        db = new SwitchableDataSource(h2);
        records = new LifeRecords();
        records.initialize(db);
    }

    private DexPlaceholders placeholders(Map<DexContent, Integer> totals, Consumer<Runnable> background) {
        var placeholders = new DexPlaceholders(db, records, totals, id -> "이름:" + id,
                () -> mainThread, background, now::get, Logger.getAnonymousLogger());
        placeholders.join(player);
        return placeholders;
    }

    private void write(DexContent content, boolean success, Map<String, Integer> items) throws Exception {
        try (var c = db.getConnection()) {
            records.attempt(c, player, content, success);
            records.caught(c, player, content, items);
        }
    }

    @Test
    void beforeTheFirstReadValuesAreEmptyAndTheReadIsScheduledOnce() {
        var placeholders = placeholders(Map.of(), queued::add);
        assertEquals("", placeholders.value(player, "dex_mining_tries"));
        assertEquals("", placeholders.value(player, "dex_mining_success")); // 읽는 중이라 다시 예약하지 않는다
        assertEquals(1, queued.size());
    }

    @Test
    void preloadSchedulesOneReadPerContentAndRequestsDoNotScheduleAgain() {
        var placeholders = placeholders(Map.of(), queued::add);
        placeholders.preload(player);
        assertEquals(DexContent.values().length, queued.size());
        assertEquals("", placeholders.value(player, "dex_mining_tries"));
        assertEquals(DexContent.values().length, queued.size());
    }

    @Test
    void afterJoinTheFirstRequestAlreadyShowsZerosForAPlayerWithNoRecords() {
        // 목적: 접속 때 미리 읽어 두므로 폰 도감을 처음 열어도 빈 값이 아니라 0이 나온다 (도감 "아직 잡은 게 없습니다" 분기).
        var placeholders = placeholders(Map.of(), Runnable::run);
        placeholders.preload(player);
        assertEquals("0", placeholders.value(player, "dex_fishing_kinds"));
        assertEquals("0", placeholders.value(player, "dex_fishing_tries"));
        assertEquals("0", placeholders.value(player, "dex_fishing_success"));
        assertEquals("", placeholders.value(player, "dex_fishing_top_1_name"));
    }

    @Test
    void valuesUseTheSameFormatForEveryContentIncludingFishing() throws Exception {
        write(DexContent.MINING, true, Map.of("shktown:iron_ore", 5, "shktown:coal", 9, "shktown:gold_ore", 1));
        write(DexContent.MINING, true, Map.of("shktown:coal", 1));
        write(DexContent.FISHING, false, Map.of());
        write(DexContent.FISHING, true, Map.of("shktown:carp", 2));
        var placeholders = placeholders(Map.of(), Runnable::run);
        for (var key : List.of("dex_mining_tries", "dex_fishing_tries")) {
            placeholders.value(player, key); // 첫 요청: 읽기 예약 (바로 실행)
        }

        assertEquals("2", placeholders.value(player, "dex_mining_tries"));
        assertEquals("2", placeholders.value(player, "dex_mining_success"));
        assertEquals("3", placeholders.value(player, "dex_mining_kinds"));
        assertEquals("이름:shktown:coal", placeholders.value(player, "dex_mining_top_1_name"));
        assertEquals("10", placeholders.value(player, "dex_mining_top_1_count"));
        assertEquals("이름:shktown:iron_ore", placeholders.value(player, "dex_mining_top_2_name"));
        assertEquals("1", placeholders.value(player, "dex_mining_top_3_count"));
        assertEquals("", placeholders.value(player, "dex_mining_top_4_name"));
        assertEquals("", placeholders.value(player, "dex_mining_top_5_count"));

        // 낚시: 배포된 fishing_* 표의 값이 같은 형식으로 나온다
        assertEquals("2", placeholders.value(player, "dex_fishing_tries"));
        assertEquals("1", placeholders.value(player, "dex_fishing_success"));
        assertEquals("1", placeholders.value(player, "dex_fishing_kinds"));
        assertEquals("2", placeholders.value(player, "dex_fishing_top_1_count"));
    }

    @Test
    void tiedCountsAreOrderedByItemIdSoTheRankingIsStable() throws Exception {
        write(DexContent.FARMING, true, Map.of("shktown:b", 2, "shktown:a", 2));
        var placeholders = placeholders(Map.of(), Runnable::run);
        placeholders.value(player, "dex_farming_tries");
        assertEquals("이름:shktown:a", placeholders.value(player, "dex_farming_top_1_name"));
        assertEquals("이름:shktown:b", placeholders.value(player, "dex_farming_top_2_name"));
    }

    @Test
    void totalComesFromConfigAndIsEmptyWhenUnset() {
        var placeholders = placeholders(Map.of(DexContent.FISHING, 42), queued::add);
        assertEquals("42", placeholders.value(player, "dex_fishing_total"));
        assertEquals("", placeholders.value(player, "dex_mining_total"));
        assertTrue(queued.isEmpty()); // 설정 값은 DB를 읽지 않는다
    }

    @Test
    void unknownContentOrValueIsLeftToPlaceholderApi() {
        var placeholders = placeholders(Map.of(), queued::add);
        assertNull(placeholders.value(player, "dex_unknown_tries"));
        assertNull(placeholders.value(player, "dex_mining"));
        assertNull(placeholders.value(player, "dex_mining_wins"));
        assertNull(placeholders.value(player, "dex_mining_top_0_name"));
        assertNull(placeholders.value(player, "dex_mining_top_6_name"));
        assertNull(placeholders.value(player, "dex_mining_top_1"));
        assertNull(placeholders.value(player, "dex_mining_top_1_icon"));
        assertNull(placeholders.value(player, "other_mining_tries"));
        assertTrue(queued.isEmpty());
    }

    @Test
    void valueIsServedFromCacheForFiveSecondsThenRefreshedInTheBackground() throws Exception {
        var placeholders = placeholders(Map.of(), Runnable::run);
        write(DexContent.COOKING, true, Map.of());
        placeholders.value(player, "dex_cooking_tries");
        assertEquals("1", placeholders.value(player, "dex_cooking_tries"));

        write(DexContent.COOKING, true, Map.of());
        now.addAndGet(DexPlaceholders.FRESH_MILLIS);
        assertEquals("1", placeholders.value(player, "dex_cooking_tries")); // 아직 신선하다
        now.addAndGet(1);
        assertEquals("1", placeholders.value(player, "dex_cooking_tries")); // 오래된 값을 돌려주고 읽기를 예약했다
        assertEquals("2", placeholders.value(player, "dex_cooking_tries"));
    }

    @Test
    void databaseFailureKeepsThePreviousValueAndDoesNotReadOnEveryRequest() throws Exception {
        var placeholders = placeholders(Map.of(), queued::add);
        write(DexContent.COOKING, true, Map.of());
        placeholders.value(player, "dex_cooking_tries");
        queued.removeFirst().run();
        assertEquals("1", placeholders.value(player, "dex_cooking_tries"));

        db.down = true;
        now.addAndGet(DexPlaceholders.FRESH_MILLIS + 1);
        placeholders.value(player, "dex_cooking_tries");
        queued.removeFirst().run(); // 읽기 실패
        assertEquals("1", placeholders.value(player, "dex_cooking_tries")); // 이전 값 유지
        assertTrue(queued.isEmpty(), "장애 중에는 신선 시간 안에서 다시 읽지 않는다");
    }

    @Test
    void offlinePlayerIsNotReadAndQuitDropsTheCache() throws Exception {
        var stranger = UUID.randomUUID();
        var placeholders = placeholders(Map.of(), queued::add);
        assertEquals("", placeholders.value(stranger, "dex_mining_tries"));
        assertTrue(queued.isEmpty(), "접속하지 않은 사람의 값은 읽지 않는다");

        write(DexContent.MINING, true, Map.of());
        placeholders.value(player, "dex_mining_tries");
        queued.removeFirst().run();
        assertEquals("1", placeholders.value(player, "dex_mining_tries"));
        placeholders.leave(player);
        assertEquals("", placeholders.value(player, "dex_mining_tries"));
        assertTrue(queued.isEmpty());
    }

    @Test
    void itemNameIsOnlyResolvedOnTheMainThread() throws Exception {
        write(DexContent.MINING, true, Map.of("shktown:iron_ore", 1));
        var placeholders = placeholders(Map.of(), Runnable::run);
        placeholders.value(player, "dex_mining_tries");
        mainThread = false;
        assertEquals("", placeholders.value(player, "dex_mining_top_1_name"));
        mainThread = true;
        assertEquals("이름:shktown:iron_ore", placeholders.value(player, "dex_mining_top_1_name"));
    }

    @Test
    void validValueRecognisesExactlyTheDocumentedNames() {
        for (var ok : List.of("tries", "success", "kinds", "total", "top_1_name", "top_5_count")) {
            assertTrue(DexPlaceholders.validValue(ok), ok);
        }
        for (var bad : List.of("", "top", "top_1", "top_10_name", "top_a_name", "TRIES", "tries_")) {
            assertEquals(false, DexPlaceholders.validValue(bad), bad);
        }
    }
}
