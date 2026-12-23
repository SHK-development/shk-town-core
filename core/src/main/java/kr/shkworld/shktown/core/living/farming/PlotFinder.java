package kr.shkworld.shktown.core.living.farming;

import kr.shkworld.shktown.core.living.farming.FarmingRules.Plot;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 맵에 이미 지어진 5×5 밭을 블록만 보고 찾는다 ({@code /shkmap plots}). 조건은 농지 등록 검사와 같다: 24칸이 밭 블록이고 가운데는 물이나
 * 밭 블록이다. 간격으로 계산하거나 추측하지 않으므로, 밭 블록이 넓게 이어져 경계를 정할 수 없는 곳은 찾지 않고 따로 알린다.
 */
public final class PlotFinder {
    private static final int SIZE = FarmingRules.PLOT_SIZE;
    private static final int HALF = SIZE / 2;
    /** 다른 블록이 이 수 이하로 섞인 5×5는 "빠진 밭"으로 알린다 (한 줄 넘게 비면 밭으로 보지 않는다). */
    static final int NEAR_LIMIT = SIZE;

    /** 농지 바닥으로 쓸 수 있는 칸. 물은 가운데 칸에서만 된다. */
    public enum Cell { SOIL, WATER }

    public record At(int x, int y, int z) {}

    /**
     * @param added     새로 찾은 밭 (ID를 붙였다)
     * @param near      다른 블록이 조금 섞여 등록할 수 없는 밭의 북서쪽 모서리
     * @param ambiguous 밭 블록이 이어져 어디까지가 한 밭인지 정할 수 없는 곳의 북서쪽 모서리 (이어진 곳마다 하나)
     * @param matched   이미 설정에 있고 맵과도 맞는 밭의 수
     */
    public record Result(List<Plot> added, List<At> near, List<At> ambiguous, int matched) {}

    private final Map<At, Cell> cells;
    private final FarmingRules.Zone zone;

    private PlotFinder(Map<At, Cell> cells, FarmingRules.Zone zone) {
        this.cells = cells;
        this.zone = zone;
    }

    /**
     * @param cells    농사 구역 안에서 읽은 밭 블록과 물
     * @param existing 지금 설정에 있는 밭. ID와 자리를 그대로 두고, 그 자리와 겹치는 밭은 새로 넣지 않는다
     * @param reserved 새 밭에 붙이지 않을 ID (설정에서 빠졌어도 주인 기록이 남은 ID를 다시 쓰면 새 밭이 그 사람 것이 된다)
     */
    public static Result find(Map<At, Cell> cells, FarmingRules.Zone zone, Collection<Plot> existing,
                              Collection<String> reserved) {
        return new PlotFinder(cells, zone).find(existing, reserved);
    }

    private Result find(Collection<Plot> existing, Collection<String> reserved) {
        var taken = new ArrayList<Plot>(existing);
        int matched = (int) existing.stream().filter(plot -> usable(corner(plot)) == SIZE * SIZE).count();
        var candidates = corners();
        var whole = candidates.stream().filter(at -> usable(at) == SIZE * SIZE).toList();
        // 가운데가 물인 밭이 먼저다. 물 칸은 다른 밭의 흙이 될 수 없어 경계가 분명하다.
        var ambiguous = new ArrayList<At>();
        var found = new ArrayList<Plot>();
        for (boolean water : new boolean[] {true, false}) {
            var free = whole.stream().filter(at -> watered(at) == water).map(this::plot)
                    .filter(plot -> taken.stream().noneMatch(plot::overlaps)).toList();
            for (var group : overlapping(free)) {
                if (group.size() == 1) {
                    found.add(group.getFirst());
                } else {
                    ambiguous.add(corner(group.getFirst()));
                }
                taken.addAll(group);
            }
        }
        var near = near(candidates, taken);
        found.sort(ORDER);
        return new Result(named(found, existing, reserved), near, List.copyOf(ambiguous), matched);
    }

    /** 온전한 밭과 겹치지 않는 곳에서, 섞인 칸이 적은 자리부터 고른다 (같으면 가운데가 물인 자리). */
    private List<At> near(Collection<At> candidates, List<Plot> taken) {
        var picked = new ArrayList<Plot>();
        candidates.stream().filter(at -> usable(at) >= SIZE * SIZE - NEAR_LIMIT && usable(at) < SIZE * SIZE).map(this::plot)
                .filter(plot -> taken.stream().noneMatch(plot::overlaps))
                .sorted(Comparator.comparingInt((Plot plot) -> -usable(corner(plot)))
                        .thenComparing(plot -> !watered(corner(plot))).thenComparing(ORDER))
                .forEach(plot -> {
                    if (picked.stream().noneMatch(plot::overlaps)) {
                        picked.add(plot);
                    }
                });
        return picked.stream().sorted(ORDER).map(PlotFinder::corner).toList();
    }

    /** 겹치는 것끼리 묶는다. 입력이 위치 순서라 묶음도 위치 순서다. */
    private static List<List<Plot>> overlapping(List<Plot> plots) {
        var groups = new ArrayList<List<Plot>>();
        var left = new LinkedHashSet<>(plots);
        while (!left.isEmpty()) {
            var group = new ArrayList<Plot>();
            group.add(left.removeFirst());
            for (int i = 0; i < group.size(); i++) {
                var from = group.get(i);
                var touching = left.stream().filter(from::overlaps).toList();
                touching.forEach(left::remove);
                group.addAll(touching);
            }
            groups.add(group);
        }
        return groups;
    }

    /** 밭 블록이 하나라도 들어 있고 농사 구역 안에 온전히 들어가는 5×5의 모서리 (작물 층 y+1도 구역 안이어야 한다). */
    private List<At> corners() {
        var corners = new HashSet<At>();
        cells.forEach((at, cell) -> {
            if (cell == Cell.SOIL) {
                for (int dx = 0; dx < SIZE; dx++) {
                    for (int dz = 0; dz < SIZE; dz++) {
                        corners.add(new At(at.x() - dx, at.y(), at.z() - dz));
                    }
                }
            }
        });
        return corners.stream().filter(at -> zone.contains(zone.world(), at.x(), at.y(), at.z())
                        && zone.contains(zone.world(), at.x() + SIZE - 1, at.y() + 1, at.z() + SIZE - 1))
                .sorted(Comparator.comparingInt(At::y).thenComparingInt(At::z).thenComparingInt(At::x)).toList();
    }

    private int usable(At corner) {
        int usable = 0;
        for (int dx = 0; dx < SIZE; dx++) {
            for (int dz = 0; dz < SIZE; dz++) {
                var cell = cells.get(new At(corner.x() + dx, corner.y(), corner.z() + dz));
                if (cell == Cell.SOIL || cell == Cell.WATER && dx == HALF && dz == HALF) {
                    usable++;
                }
            }
        }
        return usable;
    }

    private boolean watered(At corner) {
        return cells.get(new At(corner.x() + HALF, corner.y(), corner.z() + HALF)) == Cell.WATER;
    }

    private Plot plot(At corner) {
        return new Plot("", zone.world(), corner.x(), corner.y(), corner.z());
    }

    private static At corner(Plot plot) {
        return new At(plot.x(), plot.y(), plot.z());
    }

    private static final Comparator<Plot> ORDER = Comparator.comparingInt(Plot::y).thenComparingInt(Plot::z).thenComparingInt(Plot::x);

    /** 쓰지 않은 번호를 F1부터 북쪽·서쪽 순서로 붙인다. 이미 있는 밭의 ID는 바뀌지 않는다. */
    private static List<Plot> named(List<Plot> found, Collection<Plot> existing, Collection<String> reserved) {
        var used = new HashSet<String>();
        existing.forEach(plot -> used.add(plot.id().toUpperCase(Locale.ROOT)));
        reserved.forEach(id -> used.add(id.toUpperCase(Locale.ROOT)));
        var named = new ArrayList<Plot>();
        int number = 1;
        for (var plot : found) {
            while (used.contains("F" + number)) {
                number++;
            }
            named.add(new Plot("F" + number++, plot.world(), plot.x(), plot.y(), plot.z()));
        }
        return List.copyOf(named);
    }
}
