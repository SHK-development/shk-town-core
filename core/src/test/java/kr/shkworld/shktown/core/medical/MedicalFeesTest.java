package kr.shkworld.shktown.core.medical;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 의료 서비스 비용과 분배 (의료대원 기획서 차, 자.f 예시). */
class MedicalFeesTest {
    private final MedicalFees fees = MedicalFees.DRAFT;

    @Test
    void rescueSplitsBetweenMedicAndTreasury() {
        assertEquals(new MedicalFees.Split(30_000, 5_000, 25_000), fees.rescue());
    }

    @Test
    void treatmentFeeFollowsHealthAtTreatmentTime() {
        assertEquals(10_000, fees.treatment(20).total());
        assertEquals(10_000, fees.treatment(49).total());
        assertEquals(5_000, fees.treatment(80).total());
        assertEquals(5_000, fees.treatment(100).total(), "체력이 가득이어도 치료할 수 있고 5,000원");
        assertEquals(new MedicalFees.Split(10_000, 2_000, 8_000), fees.treatment(30));
        assertEquals(new MedicalFees.Split(5_000, 1_000, 4_000), fees.treatment(70));
    }

    @Test
    void exactlyThresholdCostsTheLowerFee() {
        assertEquals(5_000, fees.treatment(50).total(), "개발자 결정 2026-12-17: 정확히 50%는 5,000원 (MEDICAL-OPEN-005)");
        assertEquals(10_000, fees.treatment(49.999).total(), "50% 바로 아래는 10,000원");
        var other = new MedicalFees(30_000, 5_000, 10_000, 2_000, 5_000, 1_000, 50, true);
        assertEquals(10_000, other.treatment(50).total(), "설정으로 바꿀 수는 있다");
    }

    @Test
    void sharesCannotExceedFees() {
        assertThrows(IllegalArgumentException.class, () -> new MedicalFees(1_000, 2_000, 0, 0, 0, 0, 50, true));
        assertThrows(IllegalArgumentException.class, () -> new MedicalFees(0, 0, 0, 0, 0, 0, 100, true));
    }
}
