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
 */
public record Station(String id, String name, String profession, int maxUsers, int minRank, double successBonus,
                      double speed, Set<String> recipes) {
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
