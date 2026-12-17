package kr.shkworld.shktown.core.workbench;

import java.util.Objects;
import java.util.Set;

/**
 * 작업대 한 종류 (예: 목재 가공대, 개선 가공대, 공용 용광로). 위치는 플러그인 쪽 설정이 갖는다.
 *
 * @param maxUsers     동시 이용 인원. 0이면 제한 없음 (목공·제련은 제한 없음, 제작·재활용은 1)
 * @param minRank      이용 최소 등급 번호 ({@link Recipe#ANY_RANK}이면 제한 없음. 개선 가공대는 2급=3)
 * @param successBonus 이 작업대에서 더하는 성공률(%p)
 * @param speed        생산 속도 배율 (2.0이면 시간 절반)
 * @param recipes      이 작업대에서 쓸 수 있는 레시피 ID. 비어 있으면 profession의 모든 레시피
 * @param activeClicks 클릭 조리 횟수 (도마·믹싱볼, COOK-REQ-010). 0이면 시간제 화로형이고, 1 이상이면 시간 대신 작업대를
 *                     이 횟수만큼 좌클릭해야 한 회차를 판정한다
 * @param clickGapTicks 클릭 조리에서 이 틱보다 빠르게 들어온 클릭은 세지 않는다 (한 번의 클릭이 두 번 들어오는 일 방지). 0이면 제한 없음
 */
public record Station(String id, String name, String profession, int maxUsers, int minRank, double successBonus,
                      double speed, Set<String> recipes, int activeClicks, int clickGapTicks) {
    /** 시간제 작업대 (목공·제련·제작·재활용·오븐 등). */
    public Station(String id, String name, String profession, int maxUsers, int minRank, double successBonus,
                   double speed, Set<String> recipes) {
        this(id, name, profession, maxUsers, minRank, successBonus, speed, recipes, 0, 0);
    }

    public Station {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(profession, "profession");
        name = name == null || name.isBlank() ? id : name;
        recipes = Set.copyOf(recipes);
        if (maxUsers < 0) {
            throw new IllegalArgumentException("작업대 " + id + ": max-users는 0 이상이어야 합니다.");
        }
        if (!(speed > 0)) {
            throw new IllegalArgumentException("작업대 " + id + ": speed는 0보다 커야 합니다.");
        }
        if (activeClicks < 0 || clickGapTicks < 0) {
            throw new IllegalArgumentException("작업대 " + id + ": clicks·click-gap-ticks는 0 이상이어야 합니다.");
        }
    }

    /** 시간 대신 클릭 횟수로 한 회차를 끝내는 작업대인가 (도마·믹싱볼). */
    public boolean clickCooking() {
        return activeClicks > 0;
    }

    public boolean usableBy(int rank) {
        return minRank == Recipe.ANY_RANK || rank <= minRank;
    }

    public boolean offers(Recipe recipe) {
        return recipe.profession().equals(profession) && (recipes.isEmpty() || recipes.contains(recipe.id()));
    }

    /** 이 작업대에서 레시피 한 번에 걸리는 틱 수 (최소 1). */
    public long cycleTicks(Recipe recipe) {
        return cycleTicks(recipe.seconds());
    }

    /** 이 작업대에서 {@code seconds}초짜리 생산 한 번에 걸리는 틱 수 (최소 1). 등급별 시간처럼 레시피 시간을 바꿔 쓸 때. */
    public long cycleTicks(double seconds) {
        return Math.max(1, Math.round(seconds * 20 / speed));
    }
}
