package kr.shkworld.shktown.service.premium;

import kr.shkworld.shktown.core.credit.CreditTypes;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.credit.CreditStorage;
import kr.shkworld.shktown.persistence.premium.PremiumStorage;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.Duration;
import java.util.UUID;

/**
 * 프리미엄 이용권 구매 (크레딧 기획서 §3.바, 폰 크레딧 앱 CD 상점). [비동기] 메서드만 있다.
 *
 * <p>상태 행 잠금 → 만료 시각 확인 → CD 차감(크레딧 장부 한 줄) → 기간 부여를 한 트랜잭션으로 처리한다. 확인 화면에서
 * 본 만료 시각({@code expected})이 그대로일 때만 산다: 두 번 누르거나 그사이 기간이 바뀌면 {@link Result#CHANGED}이고 아무것도
 * 사지 않는다. 같은 구매는 장부 참조({@code premium:<uuid>:<expected>})로도 한 번만 결제된다.
 */
public final class PremiumPurchase {
    public enum Result { PURCHASED, INSUFFICIENT, CHANGED }

    /** @param expiresAt 지금 만료 시각 (기록 없으면 0) */
    public record Quote(long expiresAt, long balance) {}

    /** @param expiresAt 구매했으면 새 만료 시각, 아니면 지금 만료 시각 */
    public record Outcome(Result result, long expiresAt, long balance) {}

    private final DataSource database;
    private final PremiumStorage storage;
    private final CreditStorage credits;
    private final long price;
    private final Duration length;

    /**
     * @param price  이용권 가격 CD (설정 {@code premium.pass.price-cd})
     * @param length 이용권 기간 (설정 {@code premium.pass.days})
     */
    public PremiumPurchase(DataSource database, PremiumStorage storage, CreditStorage credits, long price,
                           Duration length) {
        if (price < 1 || length.isNegative() || length.isZero()) {
            throw new IllegalArgumentException("이용권 가격과 기간은 양수여야 합니다");
        }
        this.database = database;
        this.storage = storage;
        this.credits = credits;
        this.price = price;
        this.length = length;
    }

    public long price() {
        return price;
    }

    public Duration length() {
        return length;
    }

    public Quote quote(UUID player) throws SQLException {
        try (var c = database.getConnection()) {
            return new Quote(storage.expiresAt(c, player).orElse(0), credits.balance(c, player));
        }
    }

    public Outcome buy(UUID player, long expected, long now) throws SQLException {
        return JdbcTransaction.run(database, c -> {
            long current = storage.lock(c, player);
            if (current != expected) {
                return new Outcome(Result.CHANGED, current, credits.balance(c, player));
            }
            long expires = PremiumStorage.extended(current, length, now);
            var spent = credits.spend(c, player, price, CreditTypes.Kind.SPEND, "premium:" + player + ":" + expected,
                    "player:" + player, "프리미엄 이용권 " + length.toDays() + "일", now);
            if (spent.outcome() == CreditTypes.Outcome.INSUFFICIENT) {
                return new Outcome(Result.INSUFFICIENT, current, spent.balance());
            }
            if (!spent.applied()) {
                return new Outcome(Result.CHANGED, current, spent.balance());
            }
            storage.set(c, player, expires);
            return new Outcome(Result.PURCHASED, expires, spent.balance());
        });
    }
}
