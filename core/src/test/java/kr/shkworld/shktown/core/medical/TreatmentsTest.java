package kr.shkworld.shktown.core.medical;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TreatmentsTest {
    private static final MedicalFees.Split FEE = new MedicalFees.Split(5_000, 1_000, 4_000);
    private final UUID medic = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();
    private final UUID target = UUID.randomUUID();
    private final Treatments treatments = new Treatments(10_000);

    @Test
    void anOfferIsValidForTenSecondsOnly() {
        assertEquals(Treatments.Offered.OFFERED, treatments.offer(medic, target, 0));

        assertTrue(treatments.offerFor(target, 9_999).isPresent());
        assertTrue(treatments.offerFor(target, 10_000).isEmpty());
        assertTrue(treatments.accept(target, 10_000).isEmpty());
        assertEquals(1, treatments.expire(10_000).size());
    }

    @Test
    void acceptingHoldsBothSidesUntilTheTreatmentEnds() {
        treatments.offer(medic, target, 0);
        assertTrue(treatments.accept(target, 1_000).isPresent());

        assertTrue(treatments.busy(medic));
        assertTrue(treatments.busy(target));
        assertEquals(Treatments.Offered.MEDIC_BUSY, treatments.offer(medic, UUID.randomUUID(), 1_000));
        assertEquals(Treatments.Offered.TARGET_BUSY, treatments.offer(other, target, 1_000));
        assertTrue(treatments.accept(target, 1_000).isEmpty(), "결제 중인 수락은 다시 받지 않는다");

        var started = treatments.start(target, FEE, 2_000);
        assertEquals(medic, started.medic());
        assertEquals(started, treatments.end(target).orElseThrow());
        assertFalse(treatments.busy(medic));
        assertFalse(treatments.busy(target));
    }

    @Test
    void aFailedPaymentFreesBothSides() {
        treatments.offer(medic, target, 0);
        treatments.accept(target, 0);

        treatments.abandon(target);

        assertFalse(treatments.busy(medic));
        assertThrows(IllegalStateException.class, () -> treatments.start(target, FEE, 0));
    }

    @Test
    void holdingRightClickDoesNotRenewTheSameOffer() {
        assertEquals(Treatments.Offered.OFFERED, treatments.offer(medic, target, 0));
        assertEquals(Treatments.Offered.ALREADY_OFFERED, treatments.offer(medic, target, 200));
        assertEquals(0, treatments.offerFor(target, 0).orElseThrow().createdAt(), "유효 시간을 늘리지 않는다");
        assertEquals(Treatments.Offered.OFFERED, treatments.offer(medic, target, 10_000), "만료 뒤에는 다시 제안할 수 있다");
    }

    @Test
    void aNewerOfferReplacesTheOlderOne() {
        treatments.offer(medic, target, 0);
        treatments.offer(other, target, 5_000);

        assertEquals(other, treatments.offerFor(target, 12_000).orElseThrow().medic());
    }

    @Test
    void aMedicWhoStartedAnotherTreatmentCannotBeAccepted() {
        var second = UUID.randomUUID();
        treatments.offer(medic, target, 0);
        treatments.offer(medic, second, 0);
        treatments.accept(second, 0);

        assertTrue(treatments.accept(target, 0).isEmpty());
    }

    @Test
    void quittingClearsOffersOnEitherSide() {
        treatments.offer(medic, target, 0);
        treatments.offer(other, UUID.randomUUID(), 0);

        assertEquals(1, treatments.forget(medic).size());
        assertTrue(treatments.offerFor(target, 0).isEmpty());
    }

    @Test
    void aNewOfferTimeAlsoAppliesToOpenOffers() {
        treatments.offer(medic, target, 0);
        treatments.offerMillis(20_000);
        assertTrue(treatments.offerFor(target, 19_999).isPresent());
        assertTrue(treatments.offerFor(target, 20_000).isEmpty());
    }
}
