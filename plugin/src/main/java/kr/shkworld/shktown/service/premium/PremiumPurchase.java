package kr.shkworld.shktown.service.premium;

import kr.shkworld.shktown.core.credit.CreditTypes;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.credit.CreditStorage;
import kr.shkworld.shktown.persistence.premium.PremiumStorage;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Objects;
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

    /**
     * @param price  이용권 가격 CD (설정 {@code premium.pass.price-cd})
     * @param length 이용권 기간 (설정 {@code premium.pass.days})
     */
    public record Offer(long price, Duration length) {
        public Offer {
            if (price < 1 || length.isNegative() || length.isZero()) {
                throw new IllegalArgumentException("이용권 가격과 기간은 양수여야 합니다");
            }
        }
    }

    private final DataSource database;
    private final PremiumStorage storage;
    private final CreditStorage credits;
    private volatile Offer offer;

    public PremiumPurchase(DataSource database, PremiumStorage storage, CreditStorage credits, long price,
                           Duration length) {
        this.database = database;
        this.storage = storage;
        this.credits = credits;
        this.offer = new Offer(price, length);
    }

    /** 지금 파는 이용권. */
    public Offer offer() {
        return offer;
    }

    /** 가격·기간을 바꾼다 (설정 다시 읽기). 이미 산 기간은 그대로다. */
    public void offer(Offer offer) {
        this.offer = Objects.requireNonNull(offer);
    }

    public Quote quote(UUID player) throws SQLException {
        try (var c = database.getConnection()) {
            return new Quote(storage.expiresAt(c, player).orElse(0), credits.balance(c, player));
        }
    }

    /**
     * @param quoted   구매자가 확인 화면에서 본 이용권. 그사이 바뀌었으면 결제하지 않는다.
     * @param expected 확인 화면에서 본 만료 시각
     */
    public Outcome buy(UUID player, Offer quoted, long expected, long now) throws SQLException {
        if (!quoted.equals(offer)) {
            var current = quote(player);
            return new Outcome(Result.CHANGED, current.expiresAt(), current.balance());
        }
        return JdbcTransaction.run(database, c -> {
            long current = storage.lock(c, player);
            if (current != expected) {
                return new Outcome(Result.CHANGED, current, credits.balance(c, player));
            }
            long expires = PremiumStorage.extended(current, quoted.length(), now);
            var spent = credits.spend(c, player, quoted.price(), CreditTypes.Kind.SPEND, "premium:" + player + ":" + expected,
                    "player:" + player, "프리미엄 이용권 " + quoted.length().toDays() + "일", now);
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
