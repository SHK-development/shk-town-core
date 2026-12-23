package kr.shkworld.shktown.service.equipment;

import java.sql.SQLException;
import java.util.UUID;
import javax.sql.DataSource;
import kr.shkworld.shktown.core.credit.CreditTypes;
import kr.shkworld.shktown.persistence.credit.CreditStorage;
import kr.shkworld.shktown.persistence.JdbcTransaction;

/**
 * 외형 장비창 해금 (EQUIP-REQ-010). 크레딧 장부의 지출 기록이 곧 해금 기록이다. 같은 참조는 한 번만 빠지므로 여러 번 눌러도, 다른
 * 서버에서 동시에 눌러도 두 번 결제되지 않는다.
 */
public final class LookUnlock {
    private static final String REF = "equip-look";

    private final DataSource database;
    private final CreditStorage credits;

    public LookUnlock(DataSource database, CreditStorage credits) {
        this.database = database;
        this.credits = credits;
    }

    public boolean unlocked(UUID player) throws SQLException {
        try (var c = database.getConnection()) {
            return credits.recorded(c, player, REF);
        }
    }

    /** @return APPLIED와 DUPLICATE(이미 해금)면 해금된 상태다 */
    public CreditTypes.Result buy(UUID player, long price, long now) throws SQLException {
        return JdbcTransaction.run(database, c -> credits.spend(c, player, price, CreditTypes.Kind.SPEND, REF,
                "player:" + player, "외형 장비창 해금", now));
    }
}
