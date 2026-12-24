package kr.shkworld.shktown.core.common;

/** 글자로 그리는 진행 막대의 칸 수. 끝나기 전에는 가득 차 보이지 않게 내림한다. */
public final class ProgressCells {
    private ProgressCells() {}

    /** {@code ratio}(0~1)만큼 찬 칸 수. 범위를 벗어난 값은 0과 {@code cells}로 맞춘다. */
    public static int filled(double ratio, int cells) {
        if (!(ratio > 0)) {
            return 0;
        }
        return ratio >= 1 ? cells : (int) Math.floor(ratio * cells + 1e-9);
    }
}
