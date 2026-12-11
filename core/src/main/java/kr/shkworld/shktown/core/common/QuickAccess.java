package kr.shkworld.shktown.core.common;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 개인별 빠른 접근 목록: 즐겨찾기(사용자 지정 순서)와 최근 사용(최신이 앞). 작업대·스마트폰 등 목록마다 따로 갖는다.
 * 항목 ID만 다루고 화면이나 저장 방식은 모른다.
 */
public record QuickAccess(List<String> favorites, List<String> recent) {
    public static final QuickAccess EMPTY = new QuickAccess(List.of(), List.of());
    /** 최근 사용을 이보다 많이 기억하지 않는다 (화면 칸 수보다 넉넉한 값). */
    public static final int RECENT_LIMIT = 54;

    public QuickAccess {
        favorites = List.copyOf(favorites);
        recent = List.copyOf(recent);
    }

    /**
     * 칸에 놓을 순서: 즐겨찾기 먼저, 남는 칸은 최근 사용. 중복은 한 번만. 사용 이력이 아직 없으면 남는 칸을 기본 등록
     * 순서로 채우고, 이력이 생긴 뒤에는 비워 둔다.
     *
     * @param registered 지금 보여 줄 수 있는 항목 (기본 등록 순서). 여기에 없는 저장값은 건너뛴다
     * @param size       칸 수
     * @return 앞 칸부터 놓을 항목 ({@code size} 이하. 나머지 칸은 빈 칸)
     */
    public List<String> arrange(List<String> registered, int size) {
        var shown = new LinkedHashSet<String>();
        favorites.stream().filter(registered::contains).forEach(shown::add);
        (recent.isEmpty() ? registered : recent).stream().filter(registered::contains).forEach(shown::add);
        return shown.stream().limit(size).toList();
    }

    public boolean favorite(String id) {
        return favorites.contains(id);
    }

    /** 사용 기록: 맨 앞으로 옮긴다. */
    public QuickAccess used(String id) {
        var next = new ArrayList<>(recent);
        next.remove(id);
        next.addFirst(id);
        return new QuickAccess(favorites, next.subList(0, Math.min(next.size(), RECENT_LIMIT)));
    }

    /** 즐겨찾기면 빼고, 아니면 맨 뒤에 더한다. */
    public QuickAccess toggleFavorite(String id) {
        var next = new ArrayList<>(favorites);
        if (!next.remove(id)) {
            next.add(id);
        }
        return new QuickAccess(next, recent);
    }

    /** 즐겨찾기의 순서를 바꾼다. 즐겨찾기가 아니면 그대로다. {@code position}은 0부터이며 범위를 벗어나면 끝으로 붙인다. */
    public QuickAccess moveFavorite(String id, int position) {
        var next = new ArrayList<>(favorites);
        if (!next.remove(id)) {
            return this;
        }
        next.add(Math.max(0, Math.min(position, next.size())), id);
        return new QuickAccess(next, recent);
    }
}
