package kr.shkworld.shktown.core.living.slaughter;

import kr.shkworld.shktown.core.living.slaughter.SlaughterRules.Pen;
import kr.shkworld.shktown.core.living.slaughter.SlaughterRules.Point;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 1번 방을 같은 간격으로 복사해 지은 도축 우리들. 1번 방의 지점과 2번 방의 생성 지점만으로 나머지 방의 위치를 계산한다.
 * 퇴장 위치는 모든 방이 함께 쓴다.
 */
public final class PenRooms {
    private static final Pattern ROOM_POINT = Pattern.compile("pen_[a-z0-9-]+_(1_(spawn|entry|exit)|2_spawn)");

    private PenRooms() {}

    /** 이웃한 방 사이의 간격(블록). */
    public record Step(int x, int y, int z) {
        /**
         * 두 생성 지점이 놓인 블록의 차이. 건축물 복사는 블록 단위라서, 등록한 사람이 블록 안에서 조금 다르게 서 있어도 간격이 어긋나지
         * 않게 소수점은 버린다.
         */
        public static Step between(Point first, Point second) {
            return new Step(block(second.x()) - block(first.x()), block(second.y()) - block(first.y()),
                    block(second.z()) - block(first.z()));
        }

        public boolean isZero() {
            return x == 0 && y == 0 && z == 0;
        }

        /** 이웃한 방의 동물 생성 범위가 겹치는가. */
        public boolean overlaps(double spread) {
            return Math.abs(x) <= spread * 2 && Math.abs(z) <= spread * 2 && Math.abs(y) <= Pen.ENCLOSE_HEIGHT;
        }

        private static int block(double value) {
            return (int) Math.floor(value);
        }
    }

    /** 1번 방({@code <동물>-1})부터 {@code count}번 방까지. */
    public static List<Pen> copies(Pen first, Step step, int count) {
        var pens = new ArrayList<Pen>();
        for (int index = 0; index < count; index++) {
            pens.add(new Pen(id(first.animal(), index + 1), first.animal(), first.world(), shift(first.spawn(), step, index),
                    first.spread(), shift(first.entry(), step, index), first.exit()));
        }
        return pens;
    }

    /** 두 우리의 동물 생성 범위가 겹치는가. */
    public static boolean overlap(Pen a, Pen b) {
        double reach = a.spread() + b.spread();
        return a.world().equals(b.world()) && Math.abs(a.spawn().x() - b.spawn().x()) <= reach
                && Math.abs(a.spawn().z() - b.spawn().z()) <= reach
                && Math.abs(a.spawn().y() - b.spawn().y()) <= Pen.ENCLOSE_HEIGHT;
    }

    /** 복사한 우리의 위치를 정하는 지점 ID인가 ({@code pen_<동물>_1_spawn|entry|exit}, {@code pen_<동물>_2_spawn}). */
    public static boolean isRoomPoint(String id) {
        return ROOM_POINT.matcher(id).matches();
    }

    public static String id(String animal, int number) {
        return animal + "-" + number;
    }

    private static Point shift(Point point, Step step, int times) {
        return new Point(point.x() + (double) step.x() * times, point.y() + (double) step.y() * times,
                point.z() + (double) step.z() * times, point.yaw());
    }
}
