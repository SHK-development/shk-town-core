package kr.shkworld.shktown.service.premium;

import kr.shkworld.shktown.core.credit.CreditTypes;
import kr.shkworld.shktown.persistence.credit.CreditStorage;
import kr.shkworld.shktown.persistence.premium.PremiumStorage;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** 프리미엄 이용권 구매: CD 차감과 기간 부여가 함께 되거나 함께 안 된다. */
class PremiumPurchaseTest {
    private static final long DAY = Duration.ofDays(1).toMillis();
    private final PremiumStorage storage = new PremiumStorage();
    private final CreditStorage credits = new CreditStorage();
    private final UUID player = UUID.randomUUID();
    private JdbcDataSource db;
    private PremiumPurchase purchase;

    @BeforeEach
    void setUp() throws Exception {
        db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
        storage.initialize(db);
        credits.initialize(db);
        purchase = new PremiumPurchase(db, storage, credits, 1_250, Duration.ofDays(30));
    }

    private void grant(long amount) throws Exception {
        // CreditStorage.apply는 트랜잭션 안에서만 쓴다 (QA T-QA-033: autocommit 연결이면 가드에 걸려 단언까지 가지 못했다)
        kr.shkworld.shktown.persistence.JdbcTransaction.run(db, c -> credits.grant(c, player, amount,
                CreditTypes.Kind.GRANT, "test:" + UUID.randomUUID(), "test", "", 0));
    }

    @Test
    void purchaseSpendsCreditsAndStartsThirtyDays() throws Exception {
        grant(2_000);
        var quote = purchase.quote(player);
        assertEquals(0, quote.expiresAt());

        var outcome = purchase.buy(player, purchase.offer(), quote.expiresAt(), 5_000);

        assertEquals(PremiumPurchase.Result.PURCHASED, outcome.result());
        assertEquals(5_000 + 30 * DAY, outcome.expiresAt());
        assertEquals(750, outcome.balance());
        assertEquals(new PremiumPurchase.Quote(5_000 + 30 * DAY, 750), purchase.quote(player));
    }

    @Test
    void insufficientCreditsChangeNothing() throws Exception {
        grant(1_000);

        var outcome = purchase.buy(player, purchase.offer(), 0, 5_000);

        assertEquals(PremiumPurchase.Result.INSUFFICIENT, outcome.result());
        assertEquals(new PremiumPurchase.Quote(0, 1_000), purchase.quote(player));
    }

    /** 확인 화면을 본 뒤 운영자가 가격을 바꾸면 결제하지 않고 다시 확인하게 한다. */
    @Test
    void priceChangedAfterQuoteDoesNotCharge() throws Exception {
        grant(5_000);
        var quoted = purchase.offer();
        purchase.offer(new PremiumPurchase.Offer(2_000, Duration.ofDays(30)));

        assertEquals(PremiumPurchase.Result.CHANGED, purchase.buy(player, quoted, 0, 5_000).result());
        assertEquals(new PremiumPurchase.Quote(0, 5_000), purchase.quote(player));

        assertEquals(3_000, purchase.buy(player, purchase.offer(), 0, 5_000).balance());
    }

    @Test
    void repeatedConfirmBuysOnceAndActiveRepurchaseAppends() throws Exception {
        grant(5_000);
        var first = purchase.buy(player, purchase.offer(), 0, 5_000);
        // 같은 확인을 다시 누름: 본 만료 시각이 바뀌었으므로 사지 않는다
        var again = purchase.buy(player, purchase.offer(), 0, 6_000);
        assertEquals(PremiumPurchase.Result.CHANGED, again.result());
        assertEquals(3_750, purchase.quote(player).balance());

        // 프리미엄 중 재구매: 남은 기간 뒤에 더한다 (POLICIES 추가 8)
        var second = purchase.buy(player, purchase.offer(), first.expiresAt(), 7_000);
        assertEquals(PremiumPurchase.Result.PURCHASED, second.result());
        assertEquals(5_000 + 60 * DAY, second.expiresAt());
        assertEquals(2_500, second.balance());
    }

    @Test
    void concurrentConfirmsOfOneQuoteBuyOnce() throws Exception {
        grant(10_000);
        var pool = Executors.newFixedThreadPool(6);
        try {
            var tasks = new java.util.ArrayList<Callable<PremiumPurchase.Outcome>>();
            for (int i = 0; i < 6; i++) {
                tasks.add(() -> purchase.buy(player, purchase.offer(), 0, 5_000));
            }
            long bought = 0;
            for (var future : pool.invokeAll(tasks, 30, TimeUnit.SECONDS)) {
                if (future.get().result() == PremiumPurchase.Result.PURCHASED) {
                    bought++;
                }
            }
            assertEquals(1, bought);
            assertEquals(8_750, purchase.quote(player).balance());
        } finally {
            pool.shutdownNow();
        }
    }
}
