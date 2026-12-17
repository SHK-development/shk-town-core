package kr.shkworld.shktown.core.cooking;

import java.util.random.RandomGenerator;

/**
 * 음식을 먹은 뒤 그릇·통조림캔 같은 반환 아이템을 돌려줄지 정하는 판정 (COOK-REQ-031·032). Bukkit 없이 단위 시험한다.
 * 칸 여유 판정은 호출자가 하고(인벤토리 시뮬레이션), 여기서는 그 결과와 확률로만 정한다.
 */
public final class ReturnRoll {
    /** 결과 (RETURNED 외에는 아이템이 사라진다. 어느 쪽이든 바닥에 떨어뜨리지 않는다). */
    public enum Outcome {
        /** 인벤토리로 지급 */
        RETURNED,
        /** 칸 여유는 있었지만 확률 판정에서 파괴 (그릇의 10%) */
        BROKEN,
        /** 인벤토리에 빈 칸도, 합칠 묶음 여유도 없어 100% 파괴 */
        NO_SPACE
    }

    private ReturnRoll() {}

    /**
     * @param hasRoom       빈 칸이 있거나 같은 아이템 묶음에 합칠 여유가 있는가
     * @param returnPercent 칸 여유가 있을 때 돌려주는 확률 (0~100). 그릇 90, 콩통조림캔 100
     */
    public static Outcome roll(boolean hasRoom, int returnPercent, RandomGenerator random) {
        if (returnPercent < 0 || returnPercent > 100) {
            throw new IllegalArgumentException("반환 확률은 0~100이어야 합니다: " + returnPercent);
        }
        if (!hasRoom) {
            return Outcome.NO_SPACE; // 여유가 없으면 확률 판정 없이 파괴 (COOK-REQ-031)
        }
        return random.nextInt(100) < returnPercent ? Outcome.RETURNED : Outcome.BROKEN;
    }
}
