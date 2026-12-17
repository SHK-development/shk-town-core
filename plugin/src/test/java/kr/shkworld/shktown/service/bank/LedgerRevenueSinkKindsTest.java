package kr.shkworld.shktown.service.bank;

import static org.junit.jupiter.api.Assertions.assertEquals;

import kr.shkworld.shktown.core.bank.LedgerKind;
import kr.shkworld.shktown.service.transit.TripFareService;
import org.junit.jupiter.api.Test;

class LedgerRevenueSinkKindsTest {
    @Test
    void transitFareConfirmationIsWrittenToTheLedger() {
        assertEquals(LedgerKind.TRANSIT_FARE, LedgerRevenueSink.KINDS.get(TripFareService.TX_TYPE),
                "교통 요금이 확정되면 플레이어 장부에 남는다 (BANK-REQ-011)");
    }
}
