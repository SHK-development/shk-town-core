package kr.shkworld.shktown.service.credit;

import kr.shkworld.shktown.core.credit.CreditProduct;
import kr.shkworld.shktown.core.credit.CreditTypes;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.credit.CreditStorage;
import kr.shkworld.shktown.persistence.gift.GiftStorage;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 크레딧 상점 구매 (크레딧 기획서 §3.다·마·사, PM ③ 2026-12-17). [비동기] 메서드만 있다.
 *
 * <p>CD 차감(크레딧 장부 한 줄)과 지급을 한 트랜잭션으로 처리한다. 아이템은 선물함(대상 지정 선물)으로 보낸다: 가방이 차
 * 있거나 접속하지 않아도 잃지 않고, 플레이어가 {@code /선물함}에서 받는다. 도축 추가 도전권도 같은 아이템 상품이다
 * (SLTITEM-REQ-006: 지갑 잔액에 더하지 않는다).
 * 확인 화면마다 새 확인 번호를 만들고 장부 참조 {@code shop:<상품>:<번호>}로 결제하므로, 같은 확인을 두 번 눌러도 한 번만
 * 결제된다({@link Result#DUPLICATE}).
 */
public final class CreditShop {
    public enum Result { PURCHASED, INSUFFICIENT, DUPLICATE, NOT_ON_SALE }

    public record Outcome(Result result, long balance) {}

    private final DataSource database;
    private final CreditStorage credits;
    private final GiftStorage gifts;
    private volatile List<CreditProduct> products;

    public CreditShop(DataSource database, CreditStorage credits, GiftStorage gifts, List<CreditProduct> products) {
        this.database = database;
        this.credits = credits;
        this.gifts = gifts;
        this.products = checked(products);
    }

    /** 상품 ID가 겹치면 예외. */
    public static List<CreditProduct> checked(List<CreditProduct> products) {
        if (products.stream().map(CreditProduct::key).distinct().count() != products.size()) {
            throw new IllegalArgumentException("상품 ID가 겹칩니다");
        }
        return List.copyOf(products);
    }

    /** 판매 상품을 바꾼다 (설정 다시 읽기). */
    public void products(List<CreditProduct> products) {
        this.products = checked(products);
    }

    public List<CreditProduct> products() {
        return products;
    }

    /** ID 또는 표시 이름(공백 무시)으로 찾는다. */
    public Optional<CreditProduct> product(String keyOrName) {
        var wanted = keyOrName.replace(" ", "");
        return products.stream()
                .filter(p -> p.key().equalsIgnoreCase(wanted) || p.name().replace(" ", "").equals(wanted))
                .findFirst();
    }

    public long balance(UUID player) throws SQLException {
        try (var c = database.getConnection()) {
            return credits.balance(c, player);
        }
    }

    /** @param token 확인 화면마다 새로 만든 번호 (영문·숫자 32자 이하) */
    public Outcome buy(UUID player, CreditProduct product, String token, long now) throws SQLException {
        if (!token.matches("[A-Za-z0-9]{1,32}")) {
            throw new IllegalArgumentException("확인 번호가 올바르지 않습니다");
        }
        if (!product.onSale()) {
            return new Outcome(Result.NOT_ON_SALE, balance(player));
        }
        return JdbcTransaction.run(database, c -> {
            var spent = credits.spend(c, player, product.price(), CreditTypes.Kind.SPEND,
                    "shop:" + product.key() + ":" + token, "player:" + player, "크레딧 상점 " + product.name(), now);
            if (spent.outcome() == CreditTypes.Outcome.INSUFFICIENT) {
                return new Outcome(Result.INSUFFICIENT, spent.balance());
            }
            if (!spent.applied()) {
                return new Outcome(Result.DUPLICATE, spent.balance());
            }
            gifts.create(c, player, product.itemId(), product.amount(), "크레딧 상점: " + product.name(),
                    "credit-shop", now, null);
            return new Outcome(Result.PURCHASED, spent.balance());
        });
    }
}
