package kr.shkworld.shktown.service.treasury;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;

/**
 * 거래가 CONFIRMED로 닫히는 같은 DB 트랜잭션 안에서 수입을 귀속시키는 훅 (S14). 같은 트랜잭션이므로 거래 확정과 국고
 * 수입은 함께 반영되거나 함께 사라지며, 거래 ID를 참조 키로 쓰므로 재시도해도 두 번 들어가지 않는다.
 * 구현이 예외를 던지면 거래 확정 트랜잭션이 롤백되므로, 구현은 정책상 귀속이 없는 경우(비율 0)에는 아무것도 하지 않아야 한다.
 */
public interface RevenueSink {
    RevenueSink NONE = (c, txId, source, paid, now) -> 0;

    /** @return 국고에 귀속한 금액. 귀속하지 않았으면 0 */
    long credit(Connection c, UUID txId, String source, BigDecimal paid, Instant now) throws SQLException;

    /**
     * 국고로 가는 금액이 비율이 아니라 정해진 액수인 수입 (장비 수리: 할인을 받아도 같은 금액, EQUIP-REQ-043).
     *
     * @return 국고에 귀속한 금액. 국고에 연결하지 않은 구현은 0
     */
    default long creditFixed(Connection c, UUID txId, String source, BigDecimal paid, long treasury, Instant now) throws SQLException {
        return 0;
    }
}
