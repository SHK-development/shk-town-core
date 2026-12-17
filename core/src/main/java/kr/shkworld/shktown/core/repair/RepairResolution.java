package kr.shkworld.shktown.core.repair;

/**
 * 결과를 장비 상태에 반영한 값 (REPAIR-REQ-030~032, 040~041). 순수 함수이므로 플러그인은 이 값 그대로 아이템에 적용한다.
 *
 * @param durability 수리 후 현재 내구도 (파괴면 의미 없음)
 * @param count      수리 후 누적 성공 횟수
 * @param destroyed  장비가 사라지는지
 * @param tickets    소모하는 보호권 수
 */
public record RepairResolution(long durability, long count, boolean destroyed, int tickets) {
    public static RepairResolution of(RepairOutcome outcome, long current, long max, long count) {
        return switch (outcome) {
            case SUCCESS -> new RepairResolution(max, count + 1, false, 0);
            case PRESERVED -> new RepairResolution(current, count, false, 0);
            case DESTROYED -> new RepairResolution(current, count, true, 0);
            case PROTECTED -> new RepairResolution(current, count, false, 1);
        };
    }
}
