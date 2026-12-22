package kr.shkworld.shktown.service.bank;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import kr.shkworld.shktown.core.bank.LedgerKind;
import kr.shkworld.shktown.service.transit.TripEscrowService;
import kr.shkworld.shktown.service.transit.TripFareService;
import org.junit.jupiter.api.Test;

class LedgerRevenueSinkKindsTest {
    @Test
    void transitFareConfirmationIsWrittenToTheLedger() {
        assertEquals(LedgerKind.TRANSIT_FARE, LedgerRevenueSink.KINDS.get(TripFareService.TX_TYPE),
                "교통 요금이 확정되면 플레이어 장부에 남는다 (BANK-REQ-011)");
    }

    @Test
    void trainTicketSalesAreWrittenOnceAndRidesAreLeftToTheEscrow() {
        assertEquals(LedgerKind.TRANSIT_FARE, LedgerRevenueSink.KINDS.get("TRANSIT_TICKET"));
        assertNull(LedgerRevenueSink.KINDS.get(TripEscrowService.TX_TYPE), "확보할 때 이미 적으므로 정산 때 또 적지 않는다");
    }

    @Test
    void policeTeleportFeeConfirmationIsWrittenToTheLedger() {
        assertEquals(LedgerKind.POLICE_TELEPORT_FEE, LedgerRevenueSink.KINDS.get("POLICE_TELEPORT_FEE"),
                "경찰 이동 이용료는 장부에 소멸(지출)로 남는다 (CIVIL-REQ-026)");
    }

    @Test
    void pawnshopPaymentsAreWrittenToTheLedger() {
        assertEquals(LedgerKind.PAWN_APPRAISAL, LedgerRevenueSink.KINDS.get(
                kr.shkworld.shktown.listener.pawn.AppraisalSessions.TX_TYPE), "대리 감정료 (전당포 기획서 12-18)");
        assertEquals(LedgerKind.PAWN_BUY, LedgerRevenueSink.KINDS.get(
                kr.shkworld.shktown.listener.pawn.Pawnshop.MAGNIFIER_TX_TYPE), "돋보기 구매는 전당포 구매로 남는다");
    }
}
