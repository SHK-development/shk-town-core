package kr.shkworld.shktown.service.license;

import kr.shkworld.shktown.core.license.ProfessionalSlotBoard;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 수첩 전문 탭 칸 정보의 플레이어별 캐시 ({@link ProfessionalSlotsFeed}). Bukkit에 의존하지 않는다.
 * 장착·해제·확장으로 {@link #invalidate} 되면 값을 버리고 판을 올려, 그 전에 시작된 읽기 결과가 옛 칸을 다시 넣지 못하게 한다.
 */
final class SlotBoardCache {
    private record Cached(ProfessionalSlotBoard board, long readAt) {}

    private final long freshMillis;
    private final Map<UUID, Cached> boards = new ConcurrentHashMap<>();
    private final Map<UUID, Long> versions = new ConcurrentHashMap<>();

    SlotBoardCache(long freshMillis) {
        this.freshMillis = freshMillis;
    }

    /** 읽은 값. 없으면(처음이거나 바뀐 직후) null. */
    ProfessionalSlotBoard board(UUID player) {
        var cached = boards.get(player);
        return cached == null ? null : cached.board();
    }

    /** 값이 없거나 {@code freshMillis}보다 오래됐으면 true. */
    boolean stale(UUID player, long now) {
        var cached = boards.get(player);
        return cached == null || now - cached.readAt() > freshMillis;
    }

    /** 읽기를 시작할 때의 판. {@link #put}에 그대로 돌려준다. */
    long version(UUID player) {
        return versions.getOrDefault(player, 0L);
    }

    /** 읽기 결과를 넣는다. 읽는 사이 바뀌었으면(판이 다르면) 버리고 false. */
    boolean put(UUID player, long version, ProfessionalSlotBoard board, long now) {
        synchronized (this) {
            if (version(player) != version) {
                return false;
            }
            boards.put(player, new Cached(board, now));
            return true;
        }
    }

    /** 칸이 바뀌었다: 값을 버리고 진행 중인 읽기 결과도 무효로 한다. */
    void invalidate(UUID player) {
        synchronized (this) {
            versions.merge(player, 1L, Long::sum);
            boards.remove(player);
        }
    }

    void remove(UUID player) {
        synchronized (this) {
            boards.remove(player);
            versions.remove(player);
        }
    }
}
