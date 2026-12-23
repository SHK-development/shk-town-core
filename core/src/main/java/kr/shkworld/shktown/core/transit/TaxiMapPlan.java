package kr.shkworld.shktown.core.transit;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 택시 약도에서 목적지마다의 표식과 화면 위 자리 (TRANSIT-REQ-071). 자리는 화면 왼쪽 위 기준 px이다.
 */
public final class TaxiMapPlan {
    public static final int MARK_WIDTH = 13;
    public static final int MARK_HEIGHT = 11;
    /** 표식이 겹칠 때 가까운 순서로 시도하는 자리. 표식 하나가 막는 자리는 많아야 넷이라 한 구역에 스무 곳이 몰려도 빈자리가 남는다. */
    private static final List<int[]> SHIFTS = shifts(5);

    private final TaxiMap map;
    private final List<Mark> marks;

    /** 목적지 분류. 버스 지도에는 기차역도 함께 나온다. */
    public enum Tab {
        BUILDING, STAND, BUS;

        static Tab of(TransitMode mode) {
            return switch (mode) {
                case BUILDING -> BUILDING;
                case TAXI -> STAND;
                case BUS, TRAIN -> BUS;
            };
        }
    }

    /**
     * 목적지 하나의 표식.
     *
     * @param index 이용 화면 목적지 목록({@link TaxiMenu.View#options})에서의 순번
     * @param text  표식 위 글자
     */
    public record Mark(int index, Station station, Tab tab, String image, String text) {
    }

    /** 화면 위 사각형. */
    public record Box(int x, int y, int width, int height) {
        boolean overlaps(Box other) {
            return x < other.x + other.width && other.x < x + width && y < other.y + other.height && other.y < y + height;
        }
    }

    public record Placed(Mark mark, Box box) {
    }

    private TaxiMapPlan(TaxiMap map, List<Mark> marks) {
        this.map = map;
        this.marks = List.copyOf(marks);
    }

    /**
     * @param options 이용 화면의 목적지 목록 (같은 순서)
     * @param hubText  여러 노선이 함께 서는 정류장의 표식 글자
     * @param railText 기차역의 표식 글자
     */
    public static TaxiMapPlan of(TaxiMap map, TransitNetwork network, List<TransitOptions.Option> options, String hubText,
                                 String railText) {
        var marks = new ArrayList<Mark>();
        var count = new EnumMap<TransitMode, Integer>(TransitMode.class);
        for (int i = 0; i < options.size(); i++) {
            var station = options.get(i).station();
            var number = String.valueOf(count.merge(station.mode(), 1, Integer::sum));
            var tab = Tab.of(station.mode());
            marks.add(switch (station.mode()) {
                case BUILDING -> new Mark(i, station, tab, map.markers().building(), number);
                case TAXI -> new Mark(i, station, tab, map.markers().stand(), number);
                case TRAIN -> new Mark(i, station, tab, map.markers().rail(), railText);
                case BUS -> busMark(map, network, i, station, hubText);
            });
        }
        return new TaxiMapPlan(map, marks);
    }

    private static Mark busMark(TaxiMap map, TransitNetwork network, int index, Station station, String hubText) {
        var routes = network.routesServing(station.id());
        if (routes.size() != 1) {
            return new Mark(index, station, Tab.BUS, map.markers().hub(), hubText);
        }
        var route = routes.getFirst();
        int order = 1;
        for (var stop : route.stops()) {
            if (TransitNetwork.key(stop).equals(TransitNetwork.key(station.id()))) {
                break;
            }
            order++;
        }
        return new Mark(index, station, Tab.BUS, map.routeMarkers().getOrDefault(route.id(), ""), String.valueOf(order));
    }

    /**
     * 약도로 보여 줄 수 없는 이유. 지도에 나오지 않는 목적지가 하나라도 있으면 그곳에 갈 방법이 없어지므로 약도를 쓰지 않는다.
     */
    public Optional<String> problem() {
        for (var mark : marks) {
            var station = mark.station();
            var where = station.name() + "(" + station.id() + ")";
            if (mark.image().isEmpty()) {
                return Optional.of(where + "의 노선 표식 그림이 taxi.map.route-markers에 없습니다");
            }
            if (mark.tab() == Tab.BUS) {
                if (!map.bus().view().contains(station.x(), station.z())) {
                    return Optional.of(where + "이(가) 버스 지도 범위 밖입니다");
                }
                continue;
            }
            var zone = map.zoneAt(station.x(), station.z());
            if (zone.isEmpty()) {
                return Optional.of(where + "이(가) 어느 구역에도 들어 있지 않습니다");
            }
            if (!zone.get().sheet().view().contains(station.x(), station.z())) {
                return Optional.of(where + "이(가) " + zone.get().name() + " 구역 그림 범위 밖입니다");
            }
        }
        return Optional.empty();
    }

    /** 이 분류의 목적지 (목록 순서). */
    public List<Mark> marks(Tab tab) {
        return marks.stream().filter(mark -> mark.tab() == tab).toList();
    }

    /** 이 분류에서 구역 안에 있는 목적지. */
    public List<Mark> marks(Tab tab, TaxiMap.Zone zone) {
        return marks(tab).stream().filter(mark -> zone.range().contains(mark.station().x(), mark.station().z())).toList();
    }

    public Optional<Mark> mark(String stationId) {
        return marks.stream().filter(mark -> mark.station().id().equals(stationId)).findFirst();
    }

    /** 확인 화면에서 이 목적지를 보여 줄 그림. */
    public TaxiMap.Sheet sheet(Mark mark) {
        return mark.tab() == Tab.BUS ? map.bus()
                : map.zoneAt(mark.station().x(), mark.station().z()).map(TaxiMap.Zone::sheet).orElse(map.overview());
    }

    // --- 자리 계산 ---

    private static List<int[]> shifts(int steps) {
        var shifts = new ArrayList<int[]>();
        for (int row = -steps; row <= steps; row++) {
            for (int column = -steps; column <= steps; column++) {
                shifts.add(new int[] {column * MARK_WIDTH, row * MARK_HEIGHT});
            }
        }
        shifts.sort(Comparator.comparingInt(shift -> shift[0] * shift[0] + shift[1] * shift[1]));
        return List.copyOf(shifts);
    }

    /** 표식을 목록 순서대로 놓는다. 먼저 놓인 표식과 겹치면 가까운 빈자리로 옮기고, 모두 차 있으면 제자리에 둔다. */
    public static List<Placed> place(List<Mark> marks, TaxiMap.Area view, Box frame) {
        var placed = new ArrayList<Placed>();
        for (var mark : marks) {
            var origin = centered(mark.station().x(), mark.station().z(), view, frame, MARK_WIDTH, MARK_HEIGHT);
            Box spot = null;
            for (var shift : SHIFTS) {
                var tried = inside(new Box(origin.x() + shift[0], origin.y() + shift[1], MARK_WIDTH, MARK_HEIGHT), frame);
                if (placed.stream().noneMatch(other -> other.box().overlaps(tried))) {
                    spot = tried;
                    break;
                }
            }
            placed.add(new Placed(mark, spot == null ? inside(origin, frame) : spot));
        }
        return List.copyOf(placed);
    }

    /** 게임 좌표가 가운데에 오는 그림의 자리. */
    public static Box centered(double x, double z, TaxiMap.Area view, Box frame, int width, int height) {
        return new Box(pixelX(x, view, frame) - width / 2, pixelY(z, view, frame) - height / 2, width, height);
    }

    /** 게임 범위가 지도 위에서 차지하는 사각형. 지도 칸 밖은 잘라 낸다. */
    public static Box box(TaxiMap.Area area, TaxiMap.Area view, Box frame) {
        int left = clamp(pixelX(area.x1(), view, frame), frame.x(), frame.x() + frame.width());
        int top = clamp(pixelY(area.z1(), view, frame), frame.y(), frame.y() + frame.height());
        int right = clamp(pixelX(area.x2(), view, frame), frame.x(), frame.x() + frame.width());
        int bottom = clamp(pixelY(area.z2(), view, frame), frame.y(), frame.y() + frame.height());
        return new Box(left, top, right - left, bottom - top);
    }

    private static int pixelX(double x, TaxiMap.Area view, Box frame) {
        return frame.x() + (int) Math.floor((x - view.x1()) * frame.width() / (view.x2() - view.x1()));
    }

    private static int pixelY(double z, TaxiMap.Area view, Box frame) {
        return frame.y() + (int) Math.floor((z - view.z1()) * frame.height() / (view.z2() - view.z1()));
    }

    private static Box inside(Box box, Box frame) {
        return new Box(clamp(box.x(), frame.x(), frame.x() + frame.width() - box.width()),
                clamp(box.y(), frame.y(), frame.y() + frame.height() - box.height()), box.width(), box.height());
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
