package kr.shkworld.shktown.core.transit;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

/**
 * 같은 간격으로 지은 택시 내부 칸의 위치. 등록하는 지점을 줄이려고 1번 칸과 2번 칸(간격), 두 번째 줄의 첫 칸(줄 간격)만으로
 * 나머지를 계산한다. 보는 방향은 모든 칸이 1번 칸과 같다.
 */
public final class TaxiCells {
    private TaxiCells() {
    }

    /**
     * @param second  2번 칸. 없으면 1번 칸만 쓴다
     * @param nextRow 두 번째 줄의 첫 칸. 없으면 첫 줄만 쓴다
     * @param count   지은 칸 수
     * @param perRow  한 줄의 칸 수
     */
    public static List<Station> of(Station first, Optional<Station> second, Optional<Station> nextRow, int count, int perRow) {
        var cells = new ArrayList<Station>();
        for (int index = 0; index < count; index++) {
            int column = index % perRow;
            int row = index / perRow;
            if (column > 0 && second.isEmpty() || row > 0 && nextRow.isEmpty()) {
                continue;
            }
            cells.add(shift(first, index + 1, step(first, second, column), step(first, nextRow, row)));
        }
        return List.copyOf(cells);
    }

    /** 정사각형 간격으로 놓은 칸. 뒷좌석 연출처럼 지은 것이 없는 자리에 쓴다. */
    static List<Station> grid(Station first, int spacing, int count, int perRow) {
        return IntStream.range(0, count).mapToObj(index -> shift(first, index + 1, new int[]{index % perRow * spacing, 0, 0},
                new int[]{0, 0, index / perRow * spacing})).toList();
    }

    /** 이웃한 칸의 간격 x {@code times}. 건축물은 블록 단위로 복사하므로 등록할 때 선 자리의 소수점은 버린다. */
    private static int[] step(Station from, Optional<Station> to, int times) {
        return to.map(next -> new int[]{(block(next.x()) - block(from.x())) * times, (block(next.y()) - block(from.y())) * times,
                (block(next.z()) - block(from.z())) * times}).orElse(new int[3]);
    }

    private static Station shift(Station first, int number, int[] column, int[] row) {
        return new Station(first.id() + "#" + number, first.mode(), first.name(), first.island(), first.world(),
                first.x() + column[0] + row[0], first.y() + column[1] + row[1], first.z() + column[2] + row[2],
                first.yaw(), first.pitch(), Optional.empty());
    }

    private static int block(double value) {
        return (int) Math.floor(value);
    }
}
