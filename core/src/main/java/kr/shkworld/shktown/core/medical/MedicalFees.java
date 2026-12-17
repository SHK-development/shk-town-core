package kr.shkworld.shktown.core.medical;

/**
 * 의료 서비스 비용과 분배 (의료대원 기획서 차, medical.md MEDICAL-REQ-010·011). 값은 모두 설정이다(초안 기획서).
 *
 * @param rescueFee          응급구조 비용 (선결제, 30,000)
 * @param rescueMedicShare   그중 구급대원 몫 (5,000). 나머지는 중앙 국고
 * @param lowHealthFee       치료비: 체력이 기준 미만 (10,000)
 * @param lowHealthShare     그중 구급대원 몫 (2,000)
 * @param highHealthFee      치료비: 체력이 기준 초과 (5,000)
 * @param highHealthShare    그중 구급대원 몫 (1,000)
 * @param thresholdPercent   기준 체력 비율 (50)
 * @param thresholdIsLow     체력이 정확히 기준일 때 낮은 체력 쪽 비용(10,000)을 받는가. 개발자 결정 2026-12-17
 *                           (MEDICAL-OPEN-005): 아니다 — 자.d 표·자.f 예시대로 정확히 50%는 5,000원, false
 */
public record MedicalFees(long rescueFee, long rescueMedicShare, long lowHealthFee, long lowHealthShare,
                          long highHealthFee, long highHealthShare, double thresholdPercent, boolean thresholdIsLow) {
    public static final MedicalFees DRAFT = new MedicalFees(30_000, 5_000, 10_000, 2_000, 5_000, 1_000, 50, false);

    /** 구급대원 몫과 중앙 국고 몫. 세금은 없다 (기획서 차.c). */
    public record Split(long total, long medic, long treasury) {}

    public MedicalFees {
        share(rescueFee, rescueMedicShare);
        share(lowHealthFee, lowHealthShare);
        share(highHealthFee, highHealthShare);
        if (!(thresholdPercent > 0 && thresholdPercent < 100)) {
            throw new IllegalArgumentException("기준 체력 비율은 0~100 사이입니다: " + thresholdPercent);
        }
    }

    private static void share(long fee, long medic) {
        if (fee < 0 || medic < 0 || medic > fee) {
            throw new IllegalArgumentException("비용과 구급대원 몫이 맞지 않습니다: " + fee + "/" + medic);
        }
    }

    public Split rescue() {
        return new Split(rescueFee, rescueMedicShare, rescueFee - rescueMedicShare);
    }

    /** @param healthPercent 치료 시점 체력 비율 (0~100) */
    public Split treatment(double healthPercent) {
        boolean low = healthPercent < thresholdPercent || (thresholdIsLow && healthPercent == thresholdPercent);
        return low ? new Split(lowHealthFee, lowHealthShare, lowHealthFee - lowHealthShare)
                : new Split(highHealthFee, highHealthShare, highHealthFee - highHealthShare);
    }
}
