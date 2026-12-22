package kr.shkworld.shktown.service.workbench;

import kr.shkworld.shktown.config.workbench.BenchConfig;
import kr.shkworld.shktown.core.workbench.BenchDiagnosis;
import kr.shkworld.shktown.core.workbench.BenchInputRule;
import kr.shkworld.shktown.core.workbench.BenchSlots;
import kr.shkworld.shktown.core.workbench.Production;
import org.bukkit.entity.Player;

/**
 * 요리 조리대 화면(COOK-REQ-011·012)이 쓰는 생산 연동. 올려놓은 재료로 레시피를 찾고({@link BenchDiagnosis}), 재료가 바뀔 때 진행을
 * 이어 갈지 다시 시작할지({@link BenchInputRule}) 정해 엔진의 공개 동작({@code select}·{@code start}·{@code stop})으로 옮긴다.
 * 판정·재료 소모·경험치·추가 획득은 모두 {@link WorkbenchEngine}의 기존 주기 처리가 하므로 여기서 다시 만들지 않는다.
 * 메인 스레드에서만 쓴다.
 */
public final class CookingBench {
    private final WorkbenchEngine engine;
    private BenchConfig config;

    public CookingBench(WorkbenchEngine engine, BenchConfig config) {
        this.engine = engine;
        this.config = config;
    }

    /** workbench.yml을 다시 읽었다. 이미 열린 화면은 닫을 때까지 그대로다. */
    public void config(BenchConfig next) {
        config = next;
    }

    public BenchConfig config() {
        return config;
    }

    /** 이 조리대가 조리대 화면을 쓰는가. */
    public boolean handles(String stationId) {
        return config.kind(stationId).isPresent();
    }

    /**
     * 이 세션 조리대의 칸 규칙.
     *
     * @throws IllegalArgumentException 이 조리대가 화면을 쓰지 않거나 레시피로 칸을 정할 수 없을 때
     */
    public BenchSlots.Rules rules(WorkbenchSession session) {
        var kind = config.kind(session.placed().station().id())
                .orElseThrow(() -> new IllegalArgumentException("조리대 화면을 쓰지 않는 조리대입니다: " + session.placed().station().id()));
        return BenchSlots.forRecipes(kind, session.recipes(), config.coalItem(), config.bowlItem());
    }

    /** 지금 올려놓은 재료의 진단. 레시피는 {@link RecipeMatch}가 정하고 해금은 플레이어 등급을 따른다. */
    public BenchDiagnosis diagnose(WorkbenchSession session, SlotStock stock) {
        return BenchDiagnosis.diagnose(session.recipes(), stock.owned(), session::unlocked);
    }

    /**
     * 화면의 재료 칸이 바뀐 뒤 진행을 맞춘다 (진행 시간만 잃고 재료·실패 판정은 건드리지 않는다).
     *
     * @return 진단과, 진행 중이던 주기를 버렸는지
     */
    public Result inputsChanged(Player player, WorkbenchSession session, SlotStock stock) {
        var diagnosis = diagnose(session, stock);
        var production = session.production();
        var plan = BenchInputRule.plan(diagnosis, production.recipe(), production.state() == Production.State.RUNNING);
        if (plan.stop()) {
            engine.stop(player);
        }
        plan.select().ifPresent(recipe -> engine.select(player, recipe.id()));
        // 공간·이용료 같은 막힘이 있으면 시작하지 않고 화면이 이유를 보여 준다 (채팅 안내·거절 기록이 매번 쌓이지 않게)
        if (plan.start() && engine.blockedReason(player).isEmpty()) {
            engine.start(player);
        }
        return new Result(diagnosis, plan.stop());
    }

    /**
     * @param diagnosis 올려놓은 재료의 진단
     * @param restarted 진행 중이던 주기를 버렸다 (재료를 바꿔 처음부터 다시 시작하거나 멈췄다)
     */
    public record Result(BenchDiagnosis diagnosis, boolean restarted) {}
}
