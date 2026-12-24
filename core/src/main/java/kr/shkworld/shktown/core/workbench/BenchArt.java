package kr.shkworld.shktown.core.workbench;

import java.util.Collection;

/**
 * 요리 조리대 창의 배경 그림 (COOK-REQ-011·012). 창 제목 앞에 붙이는 CraftEngine 그림 글자를 만든다. 그림은 모두 창과 같은 크기라서
 * 한 장을 그린 뒤 그 폭만큼 되돌아가 다음 장을 겹친다. 그림 파일은 서버의 CraftEngine 리소스에 있다.
 */
public final class BenchArt {
    /** 진행 막대 그림의 단계 수. */
    public static final int BAR_STEPS = 20;

    private static final String START = "<shift:-8>";
    private static final String OVERLAY = "<shift:-177>";
    /** 제목 글이 시작하는 자리로 돌아간다. */
    private static final String END = "<shift:-169>";

    private BenchArt() {
    }

    /**
     * @param lacking 모자란 재료 칸 번호
     * @param bar    진행 막대의 단계 (0이면 그리지 않는다)
     * @param done   결과가 나온 칸 번호
     */
    public static String title(BenchSlots slots, Collection<Integer> lacking, int bar, Collection<Integer> done) {
        var art = new StringBuilder(START).append(image("base_" + (slots.kind() == BenchSlots.Kind.ASSEMBLY ? "stove"
                : slots.hasFuel() ? "coal" : "blender")));
        slots.ingredients().forEach(slot -> art.append(OVERLAY).append(image("cell_" + slot)));
        lacking.forEach(slot -> art.append(OVERLAY).append(image("short_" + slot)));
        if (bar > 0) {
            art.append(OVERLAY).append(image("bar_" + Math.min(bar, BAR_STEPS)));
        }
        done.forEach(slot -> art.append(OVERLAY).append(image("done_" + slot)));
        return art.append(END).toString();
    }

    private static String image(String name) {
        return "<image:shktown:gui/cooking_" + name + ">";
    }
}
