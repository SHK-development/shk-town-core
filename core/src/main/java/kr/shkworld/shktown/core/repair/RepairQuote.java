package kr.shkworld.shktown.core.repair;

import java.util.random.RandomGenerator;

/**
 * 수리 견적: 화면에 보이는 값이자 실제 판정의 입력이다 (REPAIR-REQ-011).
 * 확률은 만분율({@link RepairProfile#SCALE})이며 세 값의 합은 항상 SCALE이다.
 *
 * @param tier             요금 구간
 * @param fee              수리비(원). 성공·보존·파괴 모두 차감한다 (REPAIR-REQ-022)
 * @param successBp        성공 확률
 * @param preservedBp      실패 후 보존 확률
 * @param destroyBp        파괴 판정 확률. 보호권을 쓰면 "보호권 소모 확률"로 읽는다 (REPAIR-REQ-042)
 * @param destroyPercent   실패했을 때 파괴 판정이 나올 확률(%), 상한 100 적용 후
 * @param protectionUsed   보호권을 쓰는 시도인지
 */
public record RepairQuote(RepairTier tier, long fee, int successBp, int preservedBp, int destroyBp, int destroyPercent,
                          boolean protectionUsed) {
    /** 보호권이 필요한 장수. 확정 시점에 이만큼 없으면 진행하지 않는다 (REPAIR-REQ-043). */
    public int ticketsRequired() {
        return protectionUsed ? 1 : 0;
    }

    /**
     * 서버가 확정 시점에 한 번 굴린다 (REPAIR-REQ-035). 만분율 한 번의 난수로 세 구간을 가른다:
     * [0, 성공) 성공, [성공, 성공+보존) 보존, 나머지 파괴 판정. 먼저 성공/실패를 정하고 실패 때만 파괴를 정하는 것과
     * 분포가 같다. 보호권을 골랐다면 파괴 판정은 {@link RepairOutcome#PROTECTED}가 된다 (REPAIR-REQ-040).
     */
    public RepairOutcome roll(RandomGenerator random) {
        return resolve(random.nextInt(RepairProfile.SCALE));
    }

    /** 난수 값(0 이상 SCALE 미만)에서 결과를 정한다. 테스트와 경계 확인용으로 분리했다. */
    public RepairOutcome resolve(int roll) {
        if (roll < 0 || roll >= RepairProfile.SCALE) {
            throw new IllegalArgumentException("난수 범위를 벗어났습니다: " + roll);
        }
        if (roll < successBp) {
            return RepairOutcome.SUCCESS;
        }
        if (roll < successBp + preservedBp) {
            return RepairOutcome.PRESERVED;
        }
        return protectionUsed ? RepairOutcome.PROTECTED : RepairOutcome.DESTROYED;
    }
}
