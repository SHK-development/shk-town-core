package kr.shkworld.shktown.service.facility;

import kr.shkworld.shktown.core.storage.StoragePrices;
import kr.shkworld.shktown.core.storage.StorageSite;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FacilityStatusTest {
    private final UUID player = UUID.randomUUID();
    private final StoragePrices prices =
            new StoragePrices(new BigDecimal("30000"), List.of(1200L, 1700L, 2200L, 2700L, 3200L));
    private final AtomicInteger loads = new AtomicInteger();
    private final AtomicLong clock = new AtomicLong();
    private final List<Runnable> queued = new ArrayList<>();
    private boolean main;

    private FacilityStatus status() {
        return new FacilityStatus(id -> {
            loads.incrementAndGet();
            return new FacilityStatus.Wallet(500,
                    Map.of(StorageSite.PLAZA, 1, StorageSite.MINE, StoragePrices.MAX_ROWS));
        }, prices, null, () -> main, queued::add, clock::get, error -> {});
    }

    @Test
    void showsCreditRowsAndNextPrice() {
        var status = status();

        assertEquals("500", status.value(player, "credit"));
        assertEquals("1", status.value(player, "storage_plaza_rows"));
        assertEquals("1,200 CD", status.value(player, "storage_plaza_next"));
        assertEquals("30,000원", status.value(player, "storage_farm_next"));
        assertEquals("최대", status.value(player, "storage_mine_next"));
        assertEquals("-", status.value(player, "storage_nowhere_rows"));
        assertEquals("-", status.value(player, "job_working"), "알바를 쓰지 않으면 값이 없다");
        assertEquals(1, loads.get(), "같은 화면의 여러 값은 한 번만 읽는다");
    }

    @Test
    void mainThreadNeverReadsTheDatabaseItself() {
        main = true;
        var status = status();

        assertEquals("...", status.value(player, "credit"));
        assertEquals("...", status.value(player, "credit"));
        assertEquals(0, loads.get());
        assertEquals(1, queued.size(), "갱신은 한 번만 맡긴다");

        queued.getFirst().run();
        assertEquals("500", status.value(player, "credit"));
    }
}
