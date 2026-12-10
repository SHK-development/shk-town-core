package kr.shkworld.shktown.service.storage;

import kr.shkworld.shktown.core.credit.CreditTypes;
import kr.shkworld.shktown.core.credit.CreditTypes.Kind;
import kr.shkworld.shktown.core.storage.StoragePrices;
import kr.shkworld.shktown.core.storage.StorageSite;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.credit.CreditStorage;
import kr.shkworld.shktown.persistence.storage.StorageBoxStorage;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.UUID;

/** 크레딧 확장(2~6열): CD 차감과 열 추가를 한 DB 트랜잭션으로 처리한다 (둘 다 되거나 둘 다 안 된다). */
public final class StorageExpansion {
    public enum Result {
        EXPANDED,
        INSUFFICIENT,
        /** 화면을 연 뒤 열 수가 바뀌었다 (중복 클릭 등). 차감하지 않았다. */
        CHANGED
    }

    private final DataSource database;
    private final CreditStorage credits;
    private final StorageBoxStorage boxes;
    private final StoragePrices prices;

    public StorageExpansion(DataSource database, CreditStorage credits, StorageBoxStorage boxes, StoragePrices prices) {
        this.database = database;
        this.credits = credits;
        this.boxes = boxes;
        this.prices = prices;
    }

    /** [비동기] {@code currentRows}(1~5)에서 한 열을 크레딧으로 산다. */
    public Result buy(UUID player, StorageSite site, int currentRows) throws SQLException {
        long price = prices.creditsForNext(currentRows);
        // 같은 열은 한 번만 결제된다: 열 추가 조건(currentRows)과 장부 참조가 모두 막는다.
        var ref = "storage:" + site.id() + ":" + (currentRows + 1);
        try {
            return JdbcTransaction.run(database, c -> {
                var spent = credits.spend(c, player, price, Kind.SPEND, ref, "player:" + player,
                        site.displayName() + " 창고 " + (currentRows + 1) + "열", System.currentTimeMillis());
                if (spent.outcome() == CreditTypes.Outcome.INSUFFICIENT) {
                    return Result.INSUFFICIENT;
                }
                if (!spent.applied() || !boxes.addRow(c, player, site, currentRows)) {
                    throw new Changed();
                }
                return Result.EXPANDED;
            });
        } catch (Changed e) {
            return Result.CHANGED;
        }
    }

    /** 차감까지 롤백하기 위한 예외. */
    private static final class Changed extends RuntimeException {}
}
