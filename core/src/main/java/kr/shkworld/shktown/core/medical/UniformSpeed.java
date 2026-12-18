package kr.shkworld.shktown.core.medical;

import java.util.List;
import java.util.Set;

/**
 * 119 근무복 이동속도 (의료대원 기획서 다.⑤, MEDICAL-OPEN-003): 근무복 부위를 입은 수에 따라 이동속도를 올린다. 근무복은 출근의
 * 필수 조건이 아니고, 남성용·여성용 부위를 섞어 입어도 입은 부위 수로 센다. 증가 수치는 별도 의료 장비 기획서에서 정하므로 설정값이다.
 *
 * @param items     근무복 아이템 ID (CraftEngine)
 * @param byPieces  입은 부위 수(0, 1, 2, ...)별 이동속도 증가 비율. 0.05 = 5%. 목록보다 많이 입으면 마지막 값
 */
public record UniformSpeed(Set<String> items, List<Double> byPieces) {
    /** 근무복 효과 없음. */
    public static final UniformSpeed NONE = new UniformSpeed(Set.of(), List.of(0.0));

    public UniformSpeed {
        items = Set.copyOf(items);
        byPieces = List.copyOf(byPieces);
        if (byPieces.isEmpty()) {
            throw new IllegalArgumentException("speed-by-pieces가 비어 있습니다");
        }
        for (double value : byPieces) {
            if (!(value >= 0 && value < 1)) {
                throw new IllegalArgumentException("speed-by-pieces 값은 0 이상 1 미만이어야 합니다: " + value);
            }
        }
    }

    /** 효과가 있을 수 있는가: 근무복 ID가 있고 0보다 큰 증가 값이 하나라도 있다. */
    public boolean active() {
        return !items.isEmpty() && byPieces.stream().anyMatch(v -> v > 0);
    }

    public boolean isUniform(String itemId) {
        return itemId != null && items.contains(itemId);
    }

    /** 입은 부위 수에 따른 이동속도 증가 비율. */
    public double bonus(int pieces) {
        if (pieces <= 0) {
            return byPieces.get(0);
        }
        return byPieces.get(Math.min(pieces, byPieces.size() - 1));
    }
}
