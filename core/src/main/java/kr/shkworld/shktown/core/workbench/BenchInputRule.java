package kr.shkworld.shktown.core.workbench;

import java.util.Optional;

/**
 * 요리 조리대에서 재료 칸이 바뀌었을 때 진행을 어떻게 할지 정한다 (COOK-REQ-011). 재료는 한 주기가 끝날 때만 소모되므로
 * 중간에 멈추거나 바꿔도 재료·석탄이 사라지거나 실패 판정을 받는 일은 없고, 잃는 것은 진행 시간뿐이다.
 *
 * <ul>
 *   <li>같은 레시피가 계속 맞으면 진행을 이어 간다 (재료를 더 넣거나 일부를 꺼내도 레시피가 같으면 처음으로 돌아가지 않는다).</li>
 *   <li>다른 레시피가 맞게 되면 진행 중이던 주기를 버리고 새 레시피를 처음부터 시작한다.</li>
 *   <li>맞는 레시피가 없어지면 진행을 멈춘다 (진행 시간만 버린다).</li>
 *   <li>멈춰 있던 조리대는 맞는 레시피가 생기면 다시 시작한다.</li>
 * </ul>
 */
public final class BenchInputRule {
    private BenchInputRule() {}

    /**
     * @param stop   진행 중인 주기를 버린다
     * @param select 레시피를 이것으로 고른다 (이미 이 레시피면 비어 있다)
     * @param start  고른 뒤 시작을 시도한다 (공간·재료 같은 막힘이 없을 때만 실제로 시작한다)
     */
    public record Plan(boolean stop, Optional<Recipe> select, boolean start) {
        public static final Plan NONE = new Plan(false, Optional.empty(), false);
    }

    /**
     * @param diagnosis 바뀐 재료의 진단
     * @param selected  지금 고른 레시피
     * @param running   지금 생산 중인가
     */
    public static Plan plan(BenchDiagnosis diagnosis, Optional<Recipe> selected, boolean running) {
        if (diagnosis instanceof BenchDiagnosis.Ready ready) {
            boolean same = selected.filter(r -> r.id().equals(ready.recipe().id())).isPresent();
            if (running && same) {
                return Plan.NONE; // 같은 레시피가 계속 맞는다: 진행을 이어 간다
            }
            return new Plan(running, same ? Optional.empty() : Optional.of(ready.recipe()), true);
        }
        return running ? new Plan(true, Optional.empty(), false) : Plan.NONE;
    }
}
